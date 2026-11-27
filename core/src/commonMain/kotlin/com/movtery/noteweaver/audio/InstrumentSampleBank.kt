// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.io.systemFileSystem
import com.movtery.noteweaver.sound.InstrumentSound
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path

private const val TAG = "NbsSampleBank"

/**
 * 乐器音源缓存：按文件路径做 LRU 的解码 PCM 共享池
 * - 缓存键为文件绝对路径；命中时校验 mtime/长度，文件被更新则重新解码，
 *   但 mtime 与长度都不变的同路径重写无法识别（强一致需求请调用 [clear]）
 * - 解码失败不缓存，下次请求重试
 * - 可安全共享：同一 bank 可被多个引擎使用，内部以协程 [Mutex] 串行化，
 *   解码在锁外进行前会先命中检查
 */
class InstrumentSampleBank(
    /** 缓存 PCM 数据总字节上限 */
    private val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
    private val decoder: NbsSampleDecoder,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) {
    private class CacheEntry(
        val key: String,
        val fileStamp: FileStamp,
        val sample: DecodedSample,
        val bytes: Long,
        var lastUse: Long
    )

    /**
     * 文件身份戳
     */
    private data class FileStamp(val lastModified: Long, val length: Long)

    private val mutex = Mutex()
    private val cache = HashMap<String, CacheEntry>()
    private var totalBytes = 0L
    private var useCounter = 0L

    /**
     * 取乐器音源
     *
     * 缓存按规范化文件路径、mtime 和长度校验，自定义乐器 ID 仅谱面内有效，不能做键
     * @return 解码失败返回 null 且不缓存
     */
    suspend fun getSample(sound: InstrumentSound): DecodedSample? = mutex.withLock {
        val key = sound.file.normalized().toString()
        val fileStamp = sound.file.stamp()
        cache[key]?.let { entry ->
            if (entry.fileStamp == fileStamp) {
                entry.lastUse = ++useCounter
                return@withLock entry.sample
            }
            cache.remove(key)
            totalBytes -= entry.bytes
        }
        val decoded = decoder.decode(sound.file)
        if (decoded == null) {
            logger.warning(
                TAG,
                "decode failed: instrument=${sound.instrument} <- ${sound.file}"
            )
            return@withLock null
        }
        logger.info(
            TAG,
            "decoded instrument=${sound.instrument}: ${decoded.pcm.size} frames " +
                "@${decoded.sampleRate}Hz from ${sound.file}"
        )
        val bytes = decoded.pcm.size.toLong() * FLOAT_BYTES
        cache[key] = CacheEntry(key, fileStamp, decoded, bytes, ++useCounter)
        totalBytes += bytes
        evictOverCapacity()
        decoded
    }

    /** 清空缓存 */
    suspend fun clear() {
        mutex.withLock {
            cache.clear()
            totalBytes = 0L
        }
    }

    private fun evictOverCapacity() {
        if (totalBytes <= maxCacheBytes) return
        for (entry in cache.values.sortedBy { it.lastUse }) {
            if (totalBytes <= maxCacheBytes) break
            // 刚取用的样本自身超限时保留它，避免刚解码就被驱逐
            if (entry.lastUse == useCounter) break
            cache.remove(entry.key)
            totalBytes -= entry.bytes
        }
    }

    private fun Path.stamp(): FileStamp {
        val metadata = systemFileSystem.metadataOrNull(this)
        return FileStamp(
            lastModified = metadata?.lastModifiedAtMillis ?: 0L,
            length = metadata?.size ?: 0L
        )
    }

    private companion object {
        const val FLOAT_BYTES = 4
        const val DEFAULT_MAX_CACHE_BYTES = 32L * 1024 * 1024
    }
}
