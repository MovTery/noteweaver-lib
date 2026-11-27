// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import kotlin.concurrent.Volatile

/**
 * 混音线程的命令队列：投递、合并去重、阻塞轮询。
 */
internal expect class MixerCommandQueue() {
    /** 投递命令到队尾。 */
    fun enqueue(command: PlayerCommand)

    /** 移除所有满足条件的旧命令（同类配置合并去重）。 */
    fun removeMatching(predicate: (PlayerCommand) -> Boolean)

    /**
     * 阻塞取命令。
     * @return 命令；超时或被 [stopWaiting] 唤醒且队列为空时返回 null
     */
    fun poll(timeoutMillis: Long): PlayerCommand?

    /** 立即取命令；队列为空返回 null。 */
    fun pollNow(): PlayerCommand?

    /** 唤醒阻塞中的 [poll]（配合停止标记使用）。 */
    fun stopWaiting()
}

/** 混音线程宿主 */
internal interface MixerHost {
    fun start()

    val isAlive: Boolean

    /**
     * 等待线程退出。
     * @return true 表示线程已退出；false 表示超时或等待被中断
     */
    fun join(timeoutMillis: Long): Boolean
}

/** 创建平台混音线程宿主。 */
internal expect fun createMixerHost(loop: MixerLoop): MixerHost

private const val TAG = "NbsMixer"

/**
 * 单线程混音循环：编排 [NbsMixerCore]（调度与混音）与 [NbsAudioSink]（物理输出），
 * 控制命令经 [MixerCommandQueue] 投递、本循环单点消费。
 * 开播先于写入（新轨道以空缓冲启动，避免路由激活期间预写缓冲被设备丢弃）；
 * 自然播完后等缓冲排空再暂停设备，曲尾余音不被截断。
 *
 * 阻塞写提供实时背压；部分写入的剩余 PCM 会保留并续写，不会用下一块覆盖。
 * 设备通常在循环退出的 finally 中释放，engine 的 join 超时兜底也可从调用线程释放。
 *
 * 循环体对所有平台单源；[run] 在平台宿主线程上执行一次直到停止。
 */
internal class MixerLoop(
    private val sink: NbsAudioSink,
    private val queue: MixerCommandQueue,
    onState: (NbsPlaybackState) -> Unit,
    maxVoices: Int = NbsMixerCore.DEFAULT_MAX_VOICES,
    private val configureAudioThread: () -> Unit,
    private val logger: NoteWeaverLogger
) {
    internal val core = NbsMixerCore(onState, maxVoices)

    @Volatile
    internal var running = true
        private set

    private val pcmBuffer = ShortArray(SongTimeline.BLOCK_FRAMES * SongTimeline.CHANNELS)

    /** 已渲染但尚未被设备完整接受的帧数；非零时先续写，不渲染下一块。 */
    private var pendingFrames = 0

    /** 投递命令；同类的效果/音量命令做合并去重，避免连续拖动滑块时积压过期配置。 */
    fun submit(command: PlayerCommand) {
        when (command) {
            is SetEffectsCommand -> queue.removeMatching { it is SetEffectsCommand }
            is VolumeCommand -> queue.removeMatching { it is VolumeCommand }
            else -> Unit
        }
        queue.enqueue(command)
    }

    /** 请求循环退出，并唤醒阻塞中的空闲轮询。 */
    fun requestStop() {
        running = false
        queue.stopWaiting()
    }

    /** 循环主体；由平台宿主在其线程上调用一次。 */
    fun run() {
        try {
            // 音频渲染线程提权，UI/后台线程繁忙时不被抢占，避免缓冲耗尽断流
            configureAudioThread()
        } catch (e: Exception) {
            logger.warning(TAG, "failed to configure audio thread: ${e.message}")
        }

        try {
            while (running) {
                if (core.isPlaying) {
                    drainCommands()
                    if (!core.isPlaying) continue
                    // 先开播再写入：新轨道以空缓冲启动，音频路由激活期间不存在可被设备
                    // 丢弃的预写数据（已开播的轨道上这是廉价空操作），随后阻塞写自然节流
                    sink.ensureStarted()
                    if (pendingFrames == 0) {
                        core.renderBlock(pcmBuffer)
                        pendingFrames = SongTimeline.BLOCK_FRAMES
                    }
                    val written = sink.writeBlocking(pcmBuffer, pendingFrames)
                        .coerceIn(0, pendingFrames)
                    core.consumedFrames = sink.consumedFrames
                    core.onBlockWritten(written)
                    if (written in 1..<pendingFrames) {
                        // 把未接受的尾段移到缓冲区起点，下一次写从断点继续
                        pcmBuffer.copyInto(
                            destination = pcmBuffer,
                            destinationOffset = 0,
                            startIndex = written * SongTimeline.CHANNELS,
                            endIndex = pendingFrames * SongTimeline.CHANNELS
                        )
                    }
                    pendingFrames -= written
                    core.emitState()
                    // 故障后设备可能仍停在播放态，暂停它，避免半死设备继续占用路由
                    if (core.mixState == MixState.FAULT && sink.started) sink.pause()
                } else {
                    // 自然播完后：等实际写入设备的音频排空再暂停设备
                    if (sink.started && sink.consumedFrames >= core.outputFrames) {
                        sink.pause()
                        core.consumedFrames = sink.consumedFrames
                        core.emitState()
                    }
                    val command = queue.poll(200)
                    if (command != null) applyCommand(command)
                }
            }
        } finally {
            sink.release()
        }
    }

    private fun drainCommands() {
        while (true) {
            val command = queue.pollNow() ?: return
            applyCommand(command)
            if (!core.isPlaying) return
        }
    }

    private fun applyCommand(command: PlayerCommand) {
        if (command is ReleaseCommand) {
            requestStop()
            return
        }
        when (core.handleCommand(command)) {
            SinkOp.NONE -> Unit
            SinkOp.PAUSE -> sink.pause()
            SinkOp.FLUSH -> {
                pendingFrames = 0
                sink.pause()
                sink.flush()
            }
        }
    }
}
