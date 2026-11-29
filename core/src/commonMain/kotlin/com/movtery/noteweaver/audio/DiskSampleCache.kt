// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.io.systemFileSystem
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import kotlin.random.Random

private const val TAG = "NbsDiskCache"
private const val MAGIC = "NWPCM"
private const val FORMAT_VERSION = 1

/** 头部字节数：magic(5) + version(1) + sampleRate(4) + frames(4) */
private const val HEADER_BYTES = 14
private const val SUFFIX = ".pcm"

/**
 * 解码 PCM 的磁盘缓存，装饰另一个解码器。
 *
 * 缓存键为源文件路径、mtime 与长度的哈希：音源文件未变化时跨会话直接读缓存，
 * 省去重复解码；解码失败不落盘。缓存目录总量超过 [maxBytes] 时按最久未更新驱逐，
 * 刚写入的文件时间最新，不会被立即驱逐。缓存读写失败只记日志，不影响解码本身。
 */
class DiskSampleCache(
    private val delegate: NbsSampleDecoder,
    private val cacheDirectory: Path,
    /** 缓存 PCM 数据总字节上限 */
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val fileSystem: FileSystem = systemFileSystem,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsSampleDecoder {

    override suspend fun decode(file: Path): DecodedSample? {
        currentCoroutineContext().ensureActive()
        val key = cacheKey(file)
        if (key != null) {
            readCache(key)?.let { return it }
        }
        val decoded = delegate.decode(file) ?: return null
        if (key != null) {
            writeCache(key, decoded)
        }
        return decoded
    }

    /** 缓存键：源文件路径 + mtime + 长度的哈希；源文件不可读时返回 null，跳过磁盘缓存 */
    private fun cacheKey(file: Path): Path? {
        val metadata = fileSystem.metadataOrNull(file) ?: return null
        if (!metadata.isRegularFile) return null
        val stamp = "${file.normalized()}:${metadata.lastModifiedAtMillis}:${metadata.size}"
        val hash = stamp.encodeToByteArray().toByteString().sha256().hex()
        return cacheDirectory / "$hash$SUFFIX"
    }

    private fun readCache(path: Path): DecodedSample? {
        val bytes = try {
            fileSystem.read(path) { readByteArray() }
        } catch (_: Exception) {
            return null
        }
        if (bytes.size < HEADER_BYTES) return dropCorrupt(path)
        if (!bytes.copyOfRange(0, MAGIC.length).decodeToString().startsWith(MAGIC)) {
            return dropCorrupt(path)
        }
        if (bytes[MAGIC.length].toInt() != FORMAT_VERSION) return dropCorrupt(path)
        val sampleRate = bytes.intAtLe(6)
        val frames = bytes.intAtLe(10)
        if (sampleRate <= 0 || frames <= 0 ||
            bytes.size.toLong() < HEADER_BYTES + frames.toLong() * 4
        ) {
            return dropCorrupt(path)
        }
        val pcm = FloatArray(frames)
        for (index in 0 until frames) {
            pcm[index] = Float.fromBits(bytes.intAtLe(HEADER_BYTES + index * 4))
        }
        return DecodedSample(pcm, sampleRate)
    }

    private fun writeCache(path: Path, decoded: DecodedSample) {
        val tmp = cacheDirectory / "${path.name}.tmp${Random.nextLong()}"
        try {
            fileSystem.createDirectories(cacheDirectory)
            fileSystem.write(tmp) { write(encode(decoded)) }
            fileSystem.atomicMove(tmp, path)
            enforceLimit()
        } catch (e: Exception) {
            logger.warning(TAG, "cache write failed: ${e.message}")
            runCatching { fileSystem.delete(tmp) }
        }
    }

    private fun encode(decoded: DecodedSample): ByteArray {
        val frames = decoded.pcm.size
        val bytes = ByteArray(HEADER_BYTES + frames * 4)
        MAGIC.encodeToByteArray().copyInto(bytes)
        bytes[MAGIC.length] = FORMAT_VERSION.toByte()
        bytes.putIntLe(6, decoded.sampleRate)
        bytes.putIntLe(10, frames)
        for (index in 0 until frames) {
            bytes.putIntLe(HEADER_BYTES + index * 4, decoded.pcm[index].toRawBits())
        }
        return bytes
    }

    /** 缓存总量超限时按最久未更新驱逐，直到回到上限内 */
    private fun enforceLimit() {
        val entries = fileSystem.list(cacheDirectory)
            .filter { it.name.endsWith(SUFFIX) }
            .mapNotNull { path ->
                val metadata = fileSystem.metadataOrNull(path) ?: return@mapNotNull null
                if (!metadata.isRegularFile) return@mapNotNull null
                Triple(path, metadata.size ?: 0L, metadata.lastModifiedAtMillis ?: 0L)
            }
        var total = entries.sumOf { it.second }
        if (total <= maxBytes) return
        for ((path, size, _) in entries.sortedBy { it.third }) {
            if (total <= maxBytes) break
            try {
                fileSystem.delete(path)
                total -= size
            } catch (e: Exception) {
                // 可能正被其他解码读取；跳过，下次写入时再驱逐
                logger.warning(TAG, "cache evict failed: ${path.name} (${e.message})")
            }
        }
    }

    private fun dropCorrupt(path: Path): DecodedSample? {
        logger.warning(TAG, "corrupt cache entry dropped: ${path.name}")
        runCatching { fileSystem.delete(path) }
        return null
    }

    private companion object {
        /** 默认磁盘缓存上限 */
        const val DEFAULT_MAX_BYTES = 64L * 1024 * 1024
    }
}

private fun ByteArray.intAtLe(offset: Int): Int =
    (this[offset].toInt() and 0xFF) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        ((this[offset + 2].toInt() and 0xFF) shl 16) or
        (this[offset + 3].toInt() shl 24)

private fun ByteArray.putIntLe(offset: Int, value: Int) {
    this[offset] = (value and 0xFF).toByte()
    this[offset + 1] = ((value shr 8) and 0xFF).toByte()
    this[offset + 2] = ((value shr 16) and 0xFF).toByte()
    this[offset + 3] = ((value shr 24) and 0xFF).toByte()
}
