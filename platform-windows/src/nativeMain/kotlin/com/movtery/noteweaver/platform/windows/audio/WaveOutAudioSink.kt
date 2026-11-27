// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import platform.windows.WAVE_MAPPER
import kotlin.concurrent.Volatile

private const val TAG = "NbsWaveOutSink"
private const val FRAME_BYTES = 4 // 交错立体声 s16
private const val WAIT_NO_PROGRESS_LIMIT = 4

/**
 * 基于 winmm waveOut 的阻塞 PCM16 输出。
 *
 * waveOut 是异步提交模型：设备槽位（[WaveOutHandle.totalSlots]）全部占用时，
 * 写入以 10ms 步进轮询收割完成槽位；连续 [WAIT_NO_PROGRESS_LIMIT] 次收割无进展
 * 即提前返回已接受帧数，把零进展故障交给 core 的统一判定。
 * 设备延迟创建：首次写入时打开，失败报告零进展。播放头消费按完成槽位帧数累计，
 * flush（reset 丢弃未播数据）后消费基准归零重建；释放后不会重新打开设备。
 */
internal class WaveOutAudioSink internal constructor(
    private val handle: WaveOutHandle,
    private val logger: NoteWeaverLogger
) : NbsAudioSink {
    constructor(
        slotCount: Int = 8,
        maxFramesPerSlot: Int = SongTimeline.BLOCK_FRAMES,
        deviceId: UInt = WAVE_MAPPER,
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
    ) : this(
        handle = RealWaveOutHandle(
            format = WaveOutFormat(
                sampleRate = SongTimeline.OUTPUT_RATE,
                channels = SongTimeline.CHANNELS
            ),
            slotCount = slotCount,
            maxFramesPerSlot = maxFramesPerSlot,
            deviceId = deviceId,
            logger = logger
        ),
        logger = logger
    )

    @Volatile
    private var released = false

    private var encodeBuffer = ByteArray(SongTimeline.BLOCK_FRAMES * FRAME_BYTES)

    @Volatile
    override var started: Boolean = false
        private set

    override val capacityFrames: Long
        get() = (handle.totalSlots() * handle.maxFramesPerSlot()).toLong()

    private var consumed = 0L

    override val consumedFrames: Long
        get() {
            harvest()
            return consumed
        }

    private fun ensureOpen(): Boolean = handle.open()

    override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
        if (released) return 0
        if (!ensureOpen()) return 0 // 打不开设备：零进展交给 core 判定故障
        var offset = 0
        var waitsWithoutProgress = 0
        while (offset < frameCount) {
            harvest()
            val chunkFrames = minOf(
                frameCount - offset,
                handle.maxFramesPerSlot()
            )
            val chunkBytes = chunkFrames * FRAME_BYTES
            if (encodeBuffer.size < chunkBytes) {
                encodeBuffer = ByteArray(chunkBytes)
            }
            encodePcm16LittleEndian(
                pcm = pcm,
                offsetInSamples = offset * SongTimeline.CHANNELS,
                sampleCount = chunkFrames * SongTimeline.CHANNELS,
                output = encodeBuffer
            )
            if (handle.submit(encodeBuffer, chunkBytes)) {
                offset += chunkFrames
                waitsWithoutProgress = 0
                continue
            }
            // 槽位满或提交失败：等待完成槽位再重试
            harvest()
            if (handle.busySlots() > 0) {
                handle.waitForCompletion(50)
            }
            waitsWithoutProgress++
            if (waitsWithoutProgress >= WAIT_NO_PROGRESS_LIMIT) {
                logger.warning(TAG, "waveOut write stalled, returning accepted frames")
                break
            }
        }
        harvest()
        return offset
    }

    override fun ensureStarted() {
        if (released) return
        if (!started) {
            if (!ensureOpen()) return
            if (handle.restart()) {
                started = true
            } else {
                logger.warning(TAG, "failed to start waveOut")
            }
        }
    }

    override fun pause() {
        if (released) return
        if (started) {
            // 暂停失败保留 started：混音线程仍可重试，避免设备实际发声但状态被误标
            if (handle.pause()) {
                started = false
            }
        }
    }

    override fun flush() {
        if (released) return
        pause()
        // reset 丢弃全部未播数据（不计入消费），成功后消费基准归零重建
        if (handle.reset()) {
            consumed = 0L
        } else {
            logger.warning(TAG, "failed to flush waveOut")
        }
    }

    override fun release() {
        if (released) return
        released = true
        handle.close()
        started = false
        consumed = 0L
    }

    /** 收割完成槽位并把帧数计入消费。 */
    private fun harvest() {
        consumed += handle.pollCompletedFrames()
    }
}
