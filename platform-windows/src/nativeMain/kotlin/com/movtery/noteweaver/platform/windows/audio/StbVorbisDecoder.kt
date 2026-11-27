// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.audio.DecodedSample
import com.movtery.noteweaver.audio.NbsSampleDecoder
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.io.WindowsFileSystem
import com.movtery.noteweaver.platform.windows.stbvorbis.stb_vorbis_decode_memory
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.ShortVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Path
import platform.posix.free

private const val TAG = "NbsStbVorbis"
private const val SHORT_MAX_AS_FLOAT = 32768f

/**
 * 基于 stb_vorbis（公有领域静态库）的挂起 Vorbis 解码器
 *
 * 文件由 Win32 宽字符路径读入内存，`stb_vorbis_decode_memory` 一次性解码到 malloc 缓冲，
 * 转换后立即释放；失败返回 null（缺音源），取消时同样不返回部分结果。
 */
class StbVorbisDecoder(
    private val ioDispatcher: CoroutineDispatcher = windowsIODispatcher,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsSampleDecoder {

    @OptIn(ExperimentalForeignApi::class)
    override suspend fun decode(file: Path): DecodedSample? = withContext(ioDispatcher) {
        try {
            currentCoroutineContext().ensureActive()
            val bytes = WindowsFileSystem.read(file) { readByteArray() }
            if (bytes.isEmpty()) {
                logger.warning(TAG, "decode failed: $file (empty file)")
                return@withContext null
            }
            memScoped {
                val channels = alloc<IntVar>()
                val sampleRate = alloc<IntVar>()
                val output = alloc<CPointerVar<ShortVar>>()
                val frames = bytes.usePinned { pinned ->
                    stb_vorbis_decode_memory(
                        pinned.addressOf(0).reinterpret<UByteVar>(),
                        bytes.size,
                        channels.ptr,
                        sampleRate.ptr,
                        output.ptr
                    )
                }
                val outputBuffer = output.value
                try {
                    currentCoroutineContext().ensureActive()
                    if (frames <= 0 || channels.value <= 0 || sampleRate.value <= 0) {
                        logger.warning(TAG, "decode failed: $file (frames=$frames)")
                        return@memScoped null
                    }
                    val shorts = outputBuffer ?: return@memScoped null
                    val channelCount = channels.value
                    val mono = FloatArray(frames) { frame ->
                        var sum = 0f
                        for (channel in 0 until channelCount) {
                            sum += shorts[frame * channelCount + channel].toInt() / SHORT_MAX_AS_FLOAT
                        }
                        sum / channelCount
                    }
                    DecodedSample(mono, sampleRate.value)
                } finally {
                    free(outputBuffer)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warning(TAG, "decode failed: $file: ${e::class.simpleName}: ${e.message}")
            null
        }
    }
}
