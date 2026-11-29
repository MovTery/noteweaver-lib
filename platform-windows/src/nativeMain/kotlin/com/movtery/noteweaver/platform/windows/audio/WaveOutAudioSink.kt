// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import platform.windows.GetTickCount64
import platform.windows.WAVE_MAPPER
import kotlin.concurrent.Volatile

private const val TAG = "NbsWaveOutSink"
private const val FRAME_BYTES = 4 // 交错立体声 s16
private const val WAIT_NO_PROGRESS_LIMIT = 4
private const val DEFAULT_DEVICE_POLL_INTERVAL_MS = 500uL

/**
 * 基于 winmm waveOut 的阻塞 PCM16 输出。
 *
 * waveOut 是异步提交模型：设备槽位（[WaveOutHandle.totalSlots]）全部占用时，
 * 写入以 10ms 步进轮询收割完成槽位；连续 [WAIT_NO_PROGRESS_LIMIT] 次收割无进展
 * 即重开输出设备，避免失效句柄让播放器永久停留在故障状态。
 * 设备选择由调用线程发布，实际关闭与重开仍只在混音线程执行。
 */
class WaveOutAudioSink internal constructor(
    private val handle: WaveOutHandle,
    private val logger: NoteWeaverLogger,
    private val deviceProvider: WaveOutDeviceProvider? = null,
    initialDeviceId: UInt = WAVE_MAPPER,
    private val clock: () -> ULong = { GetTickCount64() }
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
        logger = logger,
        deviceProvider = WindowsWaveOutDeviceProvider,
        initialDeviceId = deviceId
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
    private var activeDeviceId = initialDeviceId

    @Volatile
    private var requestedDeviceId = initialDeviceId.toInt()

    @Volatile
    private var followDefault = initialDeviceId == WAVE_MAPPER

    @Volatile
    private var deviceChangeRequested = false

    private var lastDefaultDeviceId: String? = null
    private var nextDefaultDeviceProbeMs = 0uL

    override val consumedFrames: Long
        get() {
            harvest()
            return consumed
        }

    /** Returns a fresh snapshot for the settings UI. */
    fun outputDevices(): List<WindowsOutputDevice> = deviceProvider?.enumerate().orEmpty()

    /** Publishes a selection; the mixer thread applies it before the next write or restart. */
    fun selectOutputDevice(deviceId: String) {
        val provider = deviceProvider ?: return
        if (deviceId.isEmpty()) {
            followDefault = true
            requestedDeviceId = defaultWaveOutId(provider).toInt()
        } else {
            val resolved = provider.resolve(deviceId)
            followDefault = resolved == null
            requestedDeviceId = (resolved ?: defaultWaveOutId(provider)).toInt()
        }
        deviceChangeRequested = true
    }

    private fun ensureOpen(): Boolean = handle.open()

    override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
        if (released) return 0
        prepareDevice()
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
                logger.warning(TAG, "waveOut write stalled, reopening the output device")
                recoverWithFallback()
                break
            }
        }
        harvest()
        return offset
    }

    override fun ensureStarted() {
        if (released) return
        prepareDevice()
        if (!started) {
            if (!ensureOpen()) return
            if (handle.restart()) {
                started = true
            } else {
                logger.warning(TAG, "failed to start waveOut, reopening the output device")
                if (recoverWithFallback() && handle.restart()) {
                    started = true
                }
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
            started = false
            consumed = 0L
        } else {
            logger.warning(TAG, "failed to flush waveOut, reopening the output device")
            recoverWithFallback()
            started = false
            consumed = 0L
        }
    }

    override fun release() {
        if (released) return
        released = true
        handle.close()
        started = false
        consumed = 0L
    }

    /** Detects explicit selections and system-default changes even while the old device still works. */
    private fun prepareDevice() {
        val provider = deviceProvider
        if (provider != null) {
            val now = clock()
            if (now >= nextDefaultDeviceProbeMs) {
                nextDefaultDeviceProbeMs = now + DEFAULT_DEVICE_POLL_INTERVAL_MS
                val defaultId = provider.defaultDeviceId()
                if (defaultId != null) {
                    val previous = lastDefaultDeviceId
                    lastDefaultDeviceId = defaultId
                    if (followDefault && (previous == null || previous != defaultId)) {
                        val defaultDeviceId = provider.resolve(defaultId) ?: WAVE_MAPPER
                        if (previous != null || activeDeviceId != defaultDeviceId) {
                            requestedDeviceId = defaultDeviceId.toInt()
                            deviceChangeRequested = true
                        }
                    }
                }
            }
        }

        if (!deviceChangeRequested) return
        deviceChangeRequested = false
        activeDeviceId = requestedDeviceId.toUInt()
        recoverWithFallback()
    }

    private fun defaultWaveOutId(provider: WaveOutDeviceProvider): UInt =
        provider.defaultDeviceId()?.let(provider::resolve) ?: WAVE_MAPPER

    private fun recoverWithFallback(): Boolean {
        var recovered = recoverDevice()
        if (!recovered && activeDeviceId != WAVE_MAPPER) {
            logger.warning(TAG, "selected output is unavailable, falling back to the system default")
            activeDeviceId = deviceProvider?.let(::defaultWaveOutId) ?: WAVE_MAPPER
            followDefault = true
            requestedDeviceId = activeDeviceId.toInt()
            recovered = recoverDevice()
        }
        return recovered
    }

    /** 重新打开输出，并把旧设备未播完的提交帧记为已消费以保持时间线单调。 */
    private fun recoverDevice(): Boolean {
        harvest()
        started = false
        val recovery = handle.reopen(activeDeviceId)
        consumed += recovery.discardedFrames
        if (recovery.opened) {
            logger.info(TAG, "waveOut output device reopened: id=$activeDeviceId")
        }
        return recovery.opened
    }

    /** 收割完成槽位并把帧数计入消费。 */
    private fun harvest() {
        consumed += handle.pollCompletedFrames()
    }
}
