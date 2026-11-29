// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.io.systemFileSystem
import com.movtery.noteweaver.sound.InstrumentSound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path

private const val TAG = "NbsSampleBank"

/**
 * 乐器音源缓存：按文件路径做 LRU 的解码 PCM 共享池
 * - 缓存键为文件绝对路径；命中时校验 mtime/长度，文件被更新则重新解码，
 *   但 mtime 与长度都不变的同路径重写无法识别（强一致需求请调用 [clear]）
 * - 解码失败不缓存，下次请求重试
 * - 可安全共享：同一 bank 可被多个引擎并发使用；不同文件的解码互不阻塞，
 *   同文件的并发请求合并为一次解码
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
    /** 进行中的解码；同文件的并发请求合并到同一个 Deferred */
    private val pending = HashMap<String, Deferred<DecodedSample?>>()
    private var totalBytes = 0L
    private var useCounter = 0L

    /**
     * 解码在 bank 自有作用域进行：脱离单个调用方的取消生命周期，
     * 已开始的解码始终完成并提交缓存，被取消的装载也能让后续请求直接命中
     */
    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * 取乐器音源
     *
     * 缓存按规范化文件路径、mtime 和长度校验，自定义乐器 ID 仅谱面内有效，不能做键
     * @return 解码失败返回 null 且不缓存
     */
    suspend fun getSample(sound: InstrumentSound): DecodedSample? {
        val key = sound.file.normalized().toString()
        val fileStamp = sound.file.stamp()

        // 命中检查与 pending 合并在锁内判定，等待解码在锁外进行，
        // 不同文件的解码互不阻塞
        val decode = mutex.withLock {
            cache[key]?.let { entry ->
                if (entry.fileStamp == fileStamp) {
                    entry.lastUse = ++useCounter
                    return entry.sample
                }
                // 文件已更新：旧 PCM 失效
                cache.remove(key)
                totalBytes -= entry.bytes
            }
            pending[key] ?: startDecode(key, fileStamp, sound).also { pending[key] = it }
        }
        val decoded = decode.await()

        mutex.withLock {
            cache[key]?.let { it.lastUse = ++useCounter }
        }
        return decoded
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

    /**
     * 启动一次解码：结果在 bank 作用域内提交缓存；失败与异常都清理 pending
     * 让后续请求重试，异常转嫁给当前等待方
     */
    private fun startDecode(
        key: String,
        fileStamp: FileStamp,
        sound: InstrumentSound
    ): Deferred<DecodedSample?> = decodeScope.async {
        try {
            val decoded = decoder.decode(sound.file)
            if (decoded == null) {
                logger.warning(
                    TAG,
                    "decode failed: instrument=${sound.instrument} <- ${sound.file}"
                )
            } else {
                logger.info(
                    TAG,
                    "decoded instrument=${sound.instrument}: ${decoded.pcm.size} frames " +
                        "@${decoded.sampleRate}Hz from ${sound.file}"
                )
            }
            commit(key, fileStamp, decoded)
            decoded
        } catch (e: Throwable) {
            mutex.withLock { pending.remove(key) }
            throw e
        }
    }

    /** 提交解码结果；同 key 二次提交先移除旧条目，避免字节数重复累计 */
    private suspend fun commit(key: String, fileStamp: FileStamp, decoded: DecodedSample?) {
        mutex.withLock {
            pending.remove(key)
            if (decoded == null) return
            cache.remove(key)?.let { totalBytes -= it.bytes }
            val bytes = decoded.pcm.size.toLong() * FLOAT_BYTES
            cache[key] = CacheEntry(key, fileStamp, decoded, bytes, ++useCounter)
            totalBytes += bytes
            evictOverCapacity()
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
