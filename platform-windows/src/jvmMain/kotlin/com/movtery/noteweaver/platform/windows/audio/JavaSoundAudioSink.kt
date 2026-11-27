// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine

private const val TAG = "NbsJavaSoundSink"
private const val FRAME_BYTES = 4 // 交错立体声 s16

/**
 * 基于 Java Sound `SourceDataLine` 的 48 kHz 立体声 PCM16 输出。
 *
 * 构造时即打开设备，格式或声卡不可用会直接向接入方抛出异常。设备消费位置使用
 * `getLongFramePosition()`，flush 后以设备当前位置建立新流基准；释放后不会重新打开。
 */
class JavaSoundAudioSink internal constructor(
    private val line: SourceDataLine,
    outputFormat: AudioFormat,
    bufferFrames: Int,
    private val logger: NoteWeaverLogger
) : NbsAudioSink {

    @JvmOverloads
    @Throws(LineUnavailableException::class)
    constructor(
        bufferFrames: Int = DEFAULT_BUFFER_FRAMES,
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
    ) : this(
        line = AudioSystem.getSourceDataLine(DEFAULT_OUTPUT_FORMAT),
        outputFormat = DEFAULT_OUTPUT_FORMAT,
        bufferFrames = bufferFrames,
        logger = logger
    )

    override val capacityFrames: Long

    @Volatile
    override var started: Boolean = false
        private set

    @Volatile
    private var released = false

    private var consumed = 0L
    private var lastDeviceFrame = 0L
    private var conversionBuffer = ByteArray(SongTimeline.BLOCK_FRAMES * FRAME_BYTES)

    init {
        require(bufferFrames > 0 && bufferFrames <= Int.MAX_VALUE / FRAME_BYTES) {
            "invalid bufferFrames: $bufferFrames"
        }
        try {
            line.open(outputFormat, bufferFrames * FRAME_BYTES)
        } catch (e: Exception) {
            runCatching { line.close() }
            throw e
        }
        capacityFrames = (line.bufferSize / FRAME_BYTES).toLong()
        lastDeviceFrame = runCatching { line.longFramePosition }.getOrDefault(0L)
        logger.info(
            TAG,
            "SourceDataLine opened: buffer=${line.bufferSize}B ($capacityFrames frames)"
        )
    }

    override val consumedFrames: Long
        get() {
            updateConsumed()
            return consumed
        }

    /**
     * 编码为小端 PCM16 并阻塞写入设备，返回实际写入的帧数。
     * 设备写入失败或无进展时提前返回已写入部分，不抛异常。
     */
    override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
        if (released) return frameCount
        require(frameCount >= 0 && frameCount <= pcm.size / SongTimeline.CHANNELS) {
            "invalid frameCount: $frameCount"
        }
        val sampleCount = frameCount * SongTimeline.CHANNELS
        val byteCount = frameCount * FRAME_BYTES
        if (conversionBuffer.size < byteCount) conversionBuffer = ByteArray(byteCount)
        encodePcm16LittleEndian(pcm, 0, sampleCount, conversionBuffer)

        var offset = 0
        while (offset < byteCount && !released) {
            val written = try {
                line.write(conversionBuffer, offset, byteCount - offset)
            } catch (e: Exception) {
                logger.warning(TAG, "SourceDataLine.write failed: ${e.message}")
                break
            }
            if (written <= 0) {
                logger.warning(TAG, "SourceDataLine.write made no progress: $written bytes")
                break
            }
            offset += written
        }
        updateConsumed()
        return offset / FRAME_BYTES
    }

    /** 幂等启动设备播放；启动失败记录警告并保持未启动状态。 */
    override fun ensureStarted() {
        if (released || started) return
        val result = runCatching { line.start() }
        if (result.isSuccess) {
            started = true
        } else {
            logger.warning(TAG, "failed to start SourceDataLine: ${result.exceptionOrNull()?.message}")
        }
    }

    override fun pause() {
        if (released || !started) return
        val result = runCatching { line.stop() }
        if (result.isSuccess) {
            started = false
        } else {
            // 保留 started，core 空闲循环仍可重试，避免设备实际发声但状态被误标为停止。
            logger.warning(TAG, "failed to pause SourceDataLine: ${result.exceptionOrNull()?.message}")
        }
    }

    /** 停止并丢弃缓冲；成功时以设备当前位置重建消费基准（consumed 归零重计）。 */
    override fun flush() {
        if (released) return
        pause()
        val result = runCatching { line.flush() }
        if (result.isSuccess) {
            lastDeviceFrame = runCatching { line.longFramePosition }.getOrDefault(0L)
            consumed = 0L
        } else {
            logger.warning(TAG, "failed to flush SourceDataLine: ${result.exceptionOrNull()?.message}")
        }
    }

    /** 终态释放；stop/flush/close 全部容错，之后所有调用都是安全空操作。 */
    override fun release() {
        if (released) return
        released = true
        runCatching { line.stop() }
        runCatching { line.flush() }
        runCatching { line.close() }
        started = false
        consumed = 0L
        lastDeviceFrame = 0L
    }

    private fun updateConsumed() {
        if (released) return
        val position = runCatching { line.longFramePosition }.getOrNull() ?: return
        val delta = if (position >= lastDeviceFrame) {
            position - lastDeviceFrame
        } else {
            // DataLine flush 会归零；非主动 flush 的回退按设备流重置处理并保持总量单调。
            logger.warning(TAG, "device playback position reset: $lastDeviceFrame -> $position")
            position
        }
        if (delta > SongTimeline.BLOCK_FRAMES * 4L) {
            logger.warning(TAG, "playback head jumped $delta frames: device skipped buffered audio")
        }
        consumed += delta
        lastDeviceFrame = position
    }

    companion object {
        /** 默认设备缓冲：8 个混音块（400ms @48kHz）。 */
        const val DEFAULT_BUFFER_FRAMES: Int = SongTimeline.BLOCK_FRAMES * 8

        /** 默认输出格式：48 kHz / 16-bit / 交错立体声 / 小端。 */
        internal val DEFAULT_OUTPUT_FORMAT = AudioFormat(
            AudioFormat.Encoding.PCM_SIGNED,
            SongTimeline.OUTPUT_RATE.toFloat(),
            16,
            SongTimeline.CHANNELS,
            FRAME_BYTES,
            SongTimeline.OUTPUT_RATE.toFloat(),
            false
        )
    }
}
