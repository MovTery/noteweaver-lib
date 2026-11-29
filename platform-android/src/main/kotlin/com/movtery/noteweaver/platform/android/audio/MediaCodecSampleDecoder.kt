// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import com.movtery.noteweaver.audio.DecodedSample
import com.movtery.noteweaver.audio.NbsSampleDecoder
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.Path
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "NbsMediaCodecDecoder"

/** 解码完成时回传的输出格式 */
private data class OutputFormat(val sampleRate: Int, val channels: Int)

/**
 * 基于 `MediaExtractor + MediaCodec`（异步回调模式）的挂起音源解码器。
 *
 * codec 回调桥接为协程信号：输入槽位经通道交给装载协程喂入，输出块在回调线程内
 * 直接拷贝为 PCM16 队列（免中间字节缓冲），EOS 或错误经完成信号回传。装载协程取消时
 * 停止喂入并在 finally 释放 codec/extractor，取消异常不会被 “解码失败返回 null” 的
 * 约定吞掉。codec 持续无任何出入队进展超过 [stallTimeoutMs] 时按解码失败放弃，不无限挂起。
 * 并发解码受 [CODEC_CONCURRENCY] 个槽位限制，避免并行装载耗尽设备 codec 配额。
 * MediaCodec 保证 PCM 输出块帧对齐；块尾不完整帧丢弃，不跨块拼接。
 */
class MediaCodecSampleDecoder(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsSampleDecoder {

    /** 并发 codec 槽位 */
    private val codecSlots = Semaphore(CODEC_CONCURRENCY)

    override suspend fun decode(file: Path): DecodedSample? = codecSlots.withPermit {
        val start = System.nanoTime()
        val result = withContext(ioDispatcher) { decodeTrack(file) }
        logger.info(
            TAG,
            "decode ${file.name}: ${result?.pcm?.size ?: -1} frames in ${(System.nanoTime() - start) / 1_000_000}ms"
        )
        result
    }

    private suspend fun decodeTrack(file: Path): DecodedSample? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val callbackThread = HandlerThread("NbsAudioDecode").apply { start() }
        try {
            currentCoroutineContext().ensureActive()
            extractor.setDataSource(file.toString())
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
            val format = trackFormat ?: return null
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            extractor.selectTrack(trackIndex)

            // 轨道格式作为输出格式初值；实际输出格式以 onOutputFormatChanged 为准
            var sampleRate = intFormatOrNull(format, MediaFormat.KEY_SAMPLE_RATE) ?: 0
            var channels = intFormatOrNull(format, MediaFormat.KEY_CHANNEL_COUNT) ?: 0

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder

            val inputSlots = Channel<Int>(Channel.UNLIMITED)
            val outputs = ConcurrentLinkedQueue<ShortArray>()
            val completion = CompletableDeferred<OutputFormat>()
            // 任何成功的入队/出队都会刷新；看门狗据此判定 codec 已死
            val lastProgress = AtomicLong(System.nanoTime())

            decoder.setCallback(
                object : MediaCodec.Callback() {
                    override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                        lastProgress.set(System.nanoTime())
                        inputSlots.trySend(index)
                    }

                    override fun onOutputBufferAvailable(
                        codec: MediaCodec,
                        index: Int,
                        info: MediaCodec.BufferInfo
                    ) {
                        lastProgress.set(System.nanoTime())
                        val outputBuffer = codec.getOutputBuffer(index)
                        if (outputBuffer != null) {
                            outputBuffer.position(info.offset)
                            outputBuffer.limit(info.offset + info.size)
                            val shorts = outputBuffer
                                .order(ByteOrder.LITTLE_ENDIAN)
                                .asShortBuffer()
                            val chunk = ShortArray(shorts.remaining())
                            shorts.get(chunk)
                            outputs.add(chunk)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            completion.complete(OutputFormat(sampleRate, channels))
                        }
                    }

                    override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                        lastProgress.set(System.nanoTime())
                        sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }

                    override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                        completion.completeExceptionally(e)
                    }
                },
                Handler(callbackThread.looper)
            )
            decoder.configure(format, null, null, 0)
            decoder.start()

            coroutineScope {
                // 看门狗：无进展时让完成信号失败，喂入循环经 select 解除阻塞；
                // 解码结束时必须取消，否则 while(true) 循环会拖住整个 coroutineScope
                val watchdog = launch {
                    val stallNanos = stallTimeoutMs * 1_000_000L
                    while (true) {
                        delay(WATCHDOG_INTERVAL_MS)
                        if (System.nanoTime() - lastProgress.get() > stallNanos) {
                            logger.warning(
                                TAG,
                                "decoder stall: no codec progress in ${stallTimeoutMs}ms"
                            )
                            completion.completeExceptionally(
                                IllegalStateException("decoder stall")
                            )
                            return@launch
                        }
                    }
                }

                try {
                    var inputEos = false
                    while (!inputEos) {
                        currentCoroutineContext().ensureActive()
                        // 输出已结束（EOS 或错误）时停止喂入
                        if (completion.isCompleted) break
                        // 完成信号与输入槽位一起等待：错误或提前 EOS 时不会卡死在 receive
                        val index = select<Int?> {
                            completion.onAwait { null }
                            inputSlots.onReceive { it }
                        } ?: break
                        lastProgress.set(System.nanoTime())
                        val inputBuffer = decoder.getInputBuffer(index)!!
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(
                                index,
                                0,
                                0,
                                0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEos = true
                        } else {
                            decoder.queueInputBuffer(
                                index,
                                0,
                                size,
                                extractor.sampleTime,
                                0
                            )
                            extractor.advance()
                        }
                    }
                    // 等待输出 EOS；codec 错误与看门狗触发经异常退出
                    completion.await()
                } finally {
                    watchdog.cancel()
                }
            }

            currentCoroutineContext().ensureActive()
            val chunks = ArrayList<ShortArray>()
            while (true) {
                val chunk = outputs.poll() ?: break
                chunks.add(chunk)
            }
            if (sampleRate <= 0 || channels <= 0 || chunks.isEmpty()) {
                return null
            }
            return DecodedSample(pcm16ChunksToMonoNormalized(chunks, channels), sampleRate)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            callbackThread.quitSafely()
        }
    }

    private fun intFormatOrNull(format: MediaFormat, key: String): Int? =
        if (format.containsKey(key)) format.getInteger(key) else null

    private companion object {
        /** 默认无进展截止 */
        const val DEFAULT_STALL_TIMEOUT_MS = 10_000L // 10s

        /** 默认并发 codec 槽位数 */
        const val CODEC_CONCURRENCY = 4

        /** 看门狗轮询间隔 */
        const val WATCHDOG_INTERVAL_MS = 500L
    }
}

/**
 * 将解码器输出的 PCM16 块（小端交错多声道）转换为单声道归一化浮点 PCM。
 * 块尾不足一帧的余量丢弃，不跨块拼接。
 */
internal fun pcm16ChunksToMonoNormalized(chunks: List<ShortArray>, channels: Int): FloatArray {
    require(channels > 0) { "channels must be positive" }
    var frames = 0
    for (chunk in chunks) {
        frames += chunk.size / channels
    }
    val mono = FloatArray(frames)
    var out = 0
    for (chunk in chunks) {
        for (frame in 0 until chunk.size / channels) {
            var sum = 0
            for (channel in 0 until channels) {
                sum += chunk[frame * channels + channel].toInt()
            }
            mono[out] = (sum / channels.toFloat()) / 32768f
            out++
        }
    }
    return mono
}
