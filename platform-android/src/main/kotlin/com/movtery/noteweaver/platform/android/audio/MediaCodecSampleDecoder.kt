// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.movtery.noteweaver.audio.DecodedSample
import com.movtery.noteweaver.audio.NbsSampleDecoder
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

private const val TAG = "NbsMediaCodecDecoder"

/**
 * 基于 `MediaExtractor + MediaCodec` 的挂起音源解码器。
 *
 * 阻塞平台调用在 [ioDispatcher] 上执行；每次轮询都会检查协程取消，取消异常不会被
 * “解码失败返回 null” 的约定吞掉。codec 和 extractor 在成功、失败及取消路径均释放。
 * codec 持续无任何出入队进展超过 [stallTimeoutMs] 时按解码失败放弃，不无限挂起。
 */
class MediaCodecSampleDecoder(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsSampleDecoder {

    override suspend fun decode(file: File): DecodedSample? = withContext(ioDispatcher) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            currentCoroutineContext().ensureActive()
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIndex = index
                    trackFormat = format
                    break
                }
            }
            val format = trackFormat ?: return@withContext null
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return@withContext null
            extractor.selectTrack(trackIndex)

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                0
            }
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                0
            }

            val rawPcm = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            // 无进展截止：任何成功的入队/出队都会刷新；超时判定 codec 已死，按解码失败放弃
            var lastProgress = System.nanoTime()
            val stallNanos = stallTimeoutMs * 1_000_000L
            while (!outputEos) {
                currentCoroutineContext().ensureActive()
                if (System.nanoTime() - lastProgress > stallNanos) {
                    logger.warning(TAG, "decoder stall: no codec progress in ${stallTimeoutMs}ms")
                    return@withContext null
                }
                if (!inputEos) {
                    val inputIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        lastProgress = System.nanoTime()
                        val inputBuffer = decoder.getInputBuffer(inputIndex)!!
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEos = true
                        } else {
                            decoder.queueInputBuffer(
                                inputIndex,
                                0,
                                size,
                                extractor.sampleTime,
                                0
                            )
                            extractor.advance()
                        }
                    }
                }

                val outputIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        lastProgress = System.nanoTime()
                        val outputFormat = decoder.outputFormat
                        sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }

                    outputIndex >= 0 -> {
                        lastProgress = System.nanoTime()
                        val outputBuffer = decoder.getOutputBuffer(outputIndex)!!
                        outputBuffer.position(info.offset)
                        outputBuffer.limit(info.offset + info.size)
                        val chunk = ByteArray(info.size)
                        outputBuffer.get(chunk)
                        rawPcm.write(chunk)
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputEos = true
                        }
                    }
                }
            }

            currentCoroutineContext().ensureActive()
            if (sampleRate <= 0 || channels <= 0 || rawPcm.size() == 0) {
                return@withContext null
            }
            DecodedSample(pcm16ToMonoNormalized(rawPcm.toByteArray(), channels), sampleRate)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private companion object {
        const val TIMEOUT_US = 10_000L

        /** 默认无进展截止 */
        const val DEFAULT_STALL_TIMEOUT_MS = 10_000L // 10s
    }
}
