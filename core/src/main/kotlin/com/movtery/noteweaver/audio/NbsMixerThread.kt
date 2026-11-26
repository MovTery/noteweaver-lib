// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private const val TAG = "NbsMixer"
private const val TELEMETRY_BLOCKS = 20

/**
 * NBS 混音引擎的执行线程：单线程编排 [NbsMixerCore]（调度与混音）与 [NbsAudioSink]（物理输出），
 * 控制命令经并发队列投递、本线程单点消费。
 * 开播先于写入（新轨道以空缓冲启动，避免路由激活期间预写缓冲被设备丢弃）；
 * 自然播完后等缓冲排空再暂停设备，曲尾余音不被截断。
 *
 * [sink] 的释放只发生在 [run] 的 finally 中：无论命令、异常还是 [requestStop]，
 * 设备资源都由混音线程单点收回。平台可以通过 [configureAudioThread] 设置实时音频线程优先级。
 */
internal class NbsMixerThread(
    private val sink: NbsAudioSink,
    onState: (NbsPlaybackState) -> Unit,
    maxVoices: Int = NbsMixerCore.DEFAULT_MAX_VOICES,
    private val configureAudioThread: () -> Unit,
    private val logger: NoteWeaverLogger
) : Thread("NbsMixer") {
    private val commands = LinkedBlockingQueue<PlayerCommand>()

    @Volatile
    private var running = true

    internal val core = NbsMixerCore(onState, maxVoices, sink.capacityFrames)

    private val pcmBuffer = ShortArray(SongTimeline.BLOCK_FRAMES * SongTimeline.CHANNELS)

    // 渲染健康遥测（1 秒一条）：块耗时分布、并发峰值、缓冲深度下沿
    private var telemetryBlocks = 0
    private var telemetryCostNs = 0L
    private var telemetryCostMaxNs = 0L
    private var telemetryVoicesPeak = 0
    private var telemetryLeadMin = Long.MAX_VALUE

    /** 投递命令；同类的效果/音量命令做合并去重，避免连续拖动滑块时积压过期配置。 */
    fun submit(command: PlayerCommand) {
        when (command) {
            is SetEffectsCommand -> commands.removeIf { it is SetEffectsCommand }
            is VolumeCommand -> commands.removeIf { it is VolumeCommand }
            else -> Unit
        }
        commands.put(command)
    }

    /** 请求线程退出；中断只是唤醒空闲 poll，循环条件会接住退出。 */
    fun requestStop() {
        running = false
        interrupt()
    }

    override fun run() {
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
                    // 延迟创建的设备容量可能在开播后才确定，每块回传给墙钟锚定
                    core.leadCapacityFrames = sink.capacityFrames
                    // 先开播再写入：新轨道以空缓冲启动，音频路由激活期间不存在可被设备
                    // 丢弃的预写数据（已开播的轨道上这是廉价空操作），随后阻塞写自然节流
                    sink.ensureStarted()
                    val renderStart = System.nanoTime()
                    core.renderBlock(pcmBuffer)
                    val renderCostNs = System.nanoTime() - renderStart
                    val written = sink.writeBlocking(pcmBuffer, SongTimeline.BLOCK_FRAMES)
                    core.consumedFrames = sink.consumedFrames
                    core.onBlockWritten(written)
                    core.emitState()
                    // 故障后设备可能仍停在播放态，暂停它，避免半死设备继续占用路由
                    if (core.mixState == MixState.FAULT && sink.started) sink.pause()
                    collectTelemetry(renderCostNs)
                } else {
                    // 自然播完后：等实际写入设备的音频排空再暂停设备
                    if (sink.started && sink.consumedFrames >= core.outputFrames) {
                        sink.pause()
                        core.consumedFrames = sink.consumedFrames
                        core.emitState()
                    }
                    val command = try {
                        commands.poll(200, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        null // requestStop 的 interrupt：循环条件会接住退出
                    }
                    if (command != null) applyCommand(command)
                }
            }
        } catch (_: InterruptedException) {
            currentThread().interrupt()
        } finally {
            sink.release()
        }
    }

    private fun drainCommands() {
        while (true) {
            val command = commands.poll() ?: return
            applyCommand(command)
            if (!core.isPlaying) return
        }
    }

    private fun collectTelemetry(renderCostNs: Long) {
        telemetryCostNs += renderCostNs
        if (renderCostNs > telemetryCostMaxNs) telemetryCostMaxNs = renderCostNs
        if (core.voices.size > telemetryVoicesPeak) telemetryVoicesPeak = core.voices.size
        val lead = core.writtenFrames - core.consumedFrames
        if (lead < telemetryLeadMin) telemetryLeadMin = lead
        if (++telemetryBlocks < TELEMETRY_BLOCKS) return
        telemetryBlocks = 0
        telemetryCostNs = 0L
        telemetryCostMaxNs = 0L
        telemetryVoicesPeak = 0
        telemetryLeadMin = Long.MAX_VALUE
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
                sink.pause()
                sink.flush()
            }
        }
    }
}
