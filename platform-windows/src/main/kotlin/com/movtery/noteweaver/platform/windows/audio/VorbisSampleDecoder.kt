// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.audio.DecodedSample
import com.movtery.noteweaver.audio.NbsSampleDecoder
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import de.jarnbjo.ogg.BasicStream
import de.jarnbjo.ogg.EndOfOggStreamException
import de.jarnbjo.ogg.LogicalOggStream
import de.jarnbjo.vorbis.VorbisStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream

/**
 * 使用 J-Ogg 同步 API 解码 OGG/Vorbis 音源。
 *
 * `readPcm` 输出源采样率的大端 PCM16，随后转换为 core 所需的单声道浮点 PCM。
 * 每次读取前检查协程取消；成功、失败和取消路径都会关闭 logical/physical stream。
 */
class VorbisSampleDecoder(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsSampleDecoder {

    override suspend fun decode(file: File): DecodedSample? = withContext(ioDispatcher) {
        try {
            currentCoroutineContext().ensureActive()
            FileInputStream(file).use { input ->
                val physical = BasicStream(input)
                var vorbis: VorbisStream? = null
                try {
                    val logical = physical.logicalStreams
                        .filterIsInstance<LogicalOggStream>()
                        .singleOrNull() ?: return@withContext null
                    val decoder = VorbisStream(logical)
                    vorbis = decoder
                    val header = decoder.identificationHeader
                    val channels = header.channels
                    val sampleRate = header.sampleRate
                    if (channels <= 0 || sampleRate <= 0) return@withContext null

                    val bytes = decoder.readPcmCancellable()
                    currentCoroutineContext().ensureActive()
                    if (bytes.isEmpty()) {
                        logger.warning("NbsVorbisDecoder", "decoded stream is empty: ${file.absolutePath}")
                        return@withContext null
                    }
                    DecodedSample(pcm16BigEndianToMonoNormalized(bytes, channels), sampleRate)
                } finally {
                    runCatching { vorbis?.close() }
                    runCatching { physical.close() }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warning(
                "NbsVorbisDecoder",
                "decode failed: ${file.absolutePath}: ${e.javaClass.simpleName}: ${e.message}"
            )
            null
        }
    }

    private suspend fun VorbisStream.readPcmCancellable(): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = try {
                readPcm(buffer, 0, buffer.size)
            } catch (_: EndOfOggStreamException) {
                break
            }
            // J-Ogg 以 0 表示流结束；本地同步流不需要把 0 当作暂时无数据轮询。
            if (count <= 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
