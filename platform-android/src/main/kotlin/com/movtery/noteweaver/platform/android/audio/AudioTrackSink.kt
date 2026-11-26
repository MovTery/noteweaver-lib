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

/**
 * 基于 `AudioTrack(MODE_STREAM)` 的阻塞 PCM 输出。
 *
 * 缓冲取若干混音块与系统最小缓冲的较大者。播放头按无符号 32 位差值累计，
 * 因而跨 `AudioTrack.getPlaybackHeadPosition()` 回绕时仍保持单调。
 */
class AudioTrackSink(
    private val bufferBlocks: Int = 8,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsAudioSink {
    init {
        require(bufferBlocks > 0) { "bufferBlocks must be positive" }
    }

    @Volatile
    private var track: AudioTrack? = null

    @Volatile
    private var released = false

    /** 实际设备缓冲建立后，按真实 bufferSizeInBytes 更新。 */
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
            track?.let(::updateConsumed)
            return consumed
        }

    override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
        val output = ensureTrack() ?: return frameCount
        var offset = 0
        val total = frameCount * SongTimeline.CHANNELS
        while (offset < total) {
            val written = output.write(
                pcm,
                offset,
                total - offset,
                AudioTrack.WRITE_BLOCKING
            )
            if (written < 0) {
                logger.warning(TAG, "AudioTrack.write error: $written, dropping rest of block")
                break
            }
            offset += written
        }
        updateConsumed(output)

        val underruns = runCatching { output.underrunCount }.getOrDefault(lastUnderruns)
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
        val output = ensureTrack() ?: return
        if (!started) {
            // 启动失败不置位，下一块写入前自动重试。
            if (runCatching { output.play() }.isSuccess) started = true
        }
    }

    override fun pause() {
        val output = track ?: return
        if (started) {
            runCatching { output.pause() }
            started = false
        }
    }

    override fun flush() {
        val output = track ?: return
        pause()
        runCatching { output.flush() }
        // flush 后播放头行为无保证，以当前读数作为新流基准。
        lastHead = runCatching { output.playbackHeadPosition }.getOrDefault(0)
        consumed = 0L
        lastUnderruns = runCatching { output.underrunCount }.getOrDefault(0)
    }

    /** 释放是终态；之后的写入和启动请求不会重新创建 AudioTrack。 */
    @Synchronized
    override fun release() {
        if (released) return
        released = true
        val output = track
        track = null
        started = false
        if (output != null) {
            runCatching { output.pause() }
            runCatching { output.flush() }
            runCatching { output.release() }
        }
        consumed = 0L
        lastHead = 0
        lastUnderruns = 0
    }

    private fun updateConsumed(output: AudioTrack) {
        val head = runCatching { output.playbackHeadPosition }.getOrDefault(lastHead)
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
    private fun ensureTrack(): AudioTrack? {
        if (released) return null
        track?.let { return it }

        val blockBytes = SongTimeline.BLOCK_FRAMES * 2 * SongTimeline.CHANNELS
        val minBuffer = AudioTrack.getMinBufferSize(
            SongTimeline.OUTPUT_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferBytes = maxOf(minBuffer, blockBytes * bufferBlocks)
        return try {
            AudioTrack.Builder()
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
                .setBufferSizeInBytes(bufferBytes)
                .build()
                .also { output ->
                    logger.info(
                        TAG,
                        "AudioTrack created: buffer=${bufferBytes}B (min=${minBuffer}B)"
                    )
                    capacityFrames = bufferBytes / BYTES_PER_FRAME.toLong()
                    track = output
                }
        } catch (e: Exception) {
            logger.warning(TAG, "failed to create AudioTrack: ${e.message}")
            null
        }
    }
}
