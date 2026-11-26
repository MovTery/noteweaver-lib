// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger

private const val TAG = "NbsAudioSink"
private const val BYTES_PER_FRAME = 4 // 交错立体声 s16

/** [AudioTrack] 阻塞操作的收敛接口 */
internal interface AudioTrackHandle {
    /**
     * 启动播放
     * @return 是否成功
     */
    fun play(): Boolean

    /**
     * 暂停播放
     * @return 是否成功
     */
    fun pause(): Boolean

    /**
     * 丢弃缓冲
     * @return 是否成功
     */
    fun flush(): Boolean

    /** 终态释放（stop/flush/release 全部容错）。 */
    fun release()

    /**
     * 阻塞写入
     * @return 负值表示平台错误码
     */
    fun write(pcm: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int

    /**
     * 播放头位置（帧）
     * @return -1 表示读取失败
     */
    val headPosition: Int

    /** underrun 累计计数 */
    val underruns: Int
}

internal class RealAudioTrackHandle(private val track: AudioTrack) : AudioTrackHandle {
    override fun play() = runCatching { track.play() }.isSuccess
    override fun pause() = runCatching { track.pause() }.isSuccess
    override fun flush() = runCatching { track.flush() }.isSuccess
    override fun release() {
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
    }

    override fun write(pcm: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int =
        track.write(pcm, offsetInShorts, sizeInShorts, AudioTrack.WRITE_BLOCKING)

    override val headPosition: Int
        get() = runCatching { track.playbackHeadPosition }.getOrDefault(-1)
    override val underruns: Int
        get() = runCatching { track.underrunCount }.getOrDefault(0)
}

/**
 * 延迟创建的设备
 * @property handle 句柄
 * @property capacityFrames 实际缓冲容量（帧），容量可能大于请求值
 */
internal class CreatedAudioTrack(val handle: AudioTrackHandle, val capacityFrames: Long)

/**
 * 设备创建抽象
 */
internal fun interface AudioTrackFactory {
    /**
     * @param bufferBytes 请求的缓冲大小，实现可上调到系统最小值
     * @return null 表示设备不可用
     */
    fun create(bufferBytes: Int): CreatedAudioTrack?
}

internal object RealAudioTrackFactory : AudioTrackFactory {
    override fun create(bufferBytes: Int): CreatedAudioTrack? {
        val minBuffer = AudioTrack.getMinBufferSize(
            SongTimeline.OUTPUT_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) return null
        val size = maxOf(minBuffer, bufferBytes)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SongTimeline.OUTPUT_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(size)
            .build()
        return CreatedAudioTrack(RealAudioTrackHandle(track), track.bufferSizeInFrames.toLong())
    }
}

/**
 * 基于 `AudioTrack(MODE_STREAM)` 的阻塞 PCM 输出。
 *
 * 设备延迟创建：首次写入时建立，失败不抛出而是报告零进展，由 core 的故障
 * 判定统一处理。写入按实际接受帧数返回；pause 失败保留 started 以便重试；
 * flush 失败不重建消费基准。播放头按无符号 32 位差值累计，跨回绕保持单调。
 */
class AudioTrackSink internal constructor(
    private val bufferBlocks: Int = 8,
    deviceFactory: AudioTrackFactory = RealAudioTrackFactory,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsAudioSink {
    constructor(
        bufferBlocks: Int = 8,
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
    ) : this(bufferBlocks, RealAudioTrackFactory, logger)

    init {
        require(bufferBlocks > 0) { "bufferBlocks must be positive" }
    }

    private val factory = deviceFactory

    @Volatile
    private var device: AudioTrackHandle? = null

    @Volatile
    private var released = false

    /** 实际设备缓冲建立后，按真实容量更新；混音线程每块回传给墙钟锚定。 */
    @Volatile
    override var capacityFrames: Long = SongTimeline.BLOCK_FRAMES * bufferBlocks.toLong()
        private set

    private var consumed = 0L
    private var lastHead = 0
    private var lastUnderruns = 0

    @Volatile
    override var started: Boolean = false
        private set

    override val consumedFrames: Long
        get() {
            device?.let(::updateConsumed)
            return consumed
        }

    override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
        val output = ensureDevice() ?: return 0 // 设备不可用：报告零进展，由 core 判定故障
        var offset = 0
        val total = frameCount * SongTimeline.CHANNELS
        while (offset < total) {
            val written = try {
                output.write(pcm, offset, total - offset)
            } catch (e: Exception) {
                logger.warning(TAG, "AudioTrack.write failed: ${e.message}")
                break
            }
            if (written <= 0) {
                logger.warning(TAG, "AudioTrack.write error: $written, dropping rest of block")
                break
            }
            offset += written
        }
        updateConsumed(output)

        val underruns = output.underruns
        if (underruns > lastUnderruns) {
            logger.warning(
                TAG,
                "AudioTrack underrun x${underruns - lastUnderruns} " +
                    "(total $underruns): buffer starved"
            )
            lastUnderruns = underruns
        }
        return offset / SongTimeline.CHANNELS
    }

    override fun ensureStarted() {
        val output = ensureDevice() ?: return
        if (!started) {
            // 启动失败不置位，下一块写入前自动重试。
            started = output.play()
        }
    }

    override fun pause() {
        val output = device ?: return
        if (started) {
            // 暂停失败保留 started：混音线程仍可重试，避免设备实际发声但状态被误标
            if (output.pause()) started = false
        }
    }

    override fun flush() {
        val output = device ?: return
        pause()
        // flush 失败保留旧流基准，避免把设备游标错误归零造成进度跳变
        if (output.flush()) {
            // flush 后播放头行为无保证，以当前读数作为新流基准；读取失败保留旧基准
            output.headPosition.takeIf { it >= 0 }?.let { lastHead = it }
            consumed = 0L
            lastUnderruns = output.underruns
        }
    }

    /** 释放是终态；之后的写入和启动请求不会重新创建 AudioTrack。 */
    @Synchronized
    override fun release() {
        if (released) return
        released = true
        val output = device
        device = null
        started = false
        output?.release()
        consumed = 0L
        lastHead = 0
        lastUnderruns = 0
    }

    private fun updateConsumed(output: AudioTrackHandle) {
        val head = output.headPosition
        if (head < 0) return // 读取失败：保持基准不动，消费游标不前进也不回退
        val delta = (head - lastHead).toLong() and 0xFFFFFFFFL
        if (delta > SongTimeline.BLOCK_FRAMES * 4L) {
            logger.warning(
                TAG,
                "playback head jumped $delta frames (~${delta / 48}ms): " +
                    "device skipped buffered audio"
            )
        }
        consumed += delta
        lastHead = head
    }

    @Synchronized
    private fun ensureDevice(): AudioTrackHandle? {
        if (released) return null
        device?.let { return it }
        val blockBytes = SongTimeline.BLOCK_FRAMES * 2 * SongTimeline.CHANNELS
        val created = try {
            factory.create(blockBytes * bufferBlocks)
        } catch (e: Exception) {
            logger.warning(TAG, "failed to create AudioTrack: ${e.message}")
            null
        } ?: return null
        logger.info(TAG, "AudioTrack created: capacity=${created.capacityFrames} frames")
        capacityFrames = created.capacityFrames
        device = created.handle
        return created.handle
    }
}
