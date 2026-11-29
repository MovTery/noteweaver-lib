// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.controller

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsParser
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.io.systemFileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path

private const val TAG = "NbsLibrary"
private const val NBS_SUFFIX = ".nbs"

/**
 * 曲库条目：谱面文件与其预解析结果。
 * 解析在扫描期完成，装载选曲时不需要二次读盘。
 */
data class NbsLibraryEntry(
    /** 谱面文件。 */
    val file: Path,
    /** 预解析的谱面；保证解析成功。 */
    val song: NbsSong
)

/**
 * 曲库来源 SPI；实现决定曲库内容与顺序。
 * 返回列表的顺序即控制器状态中的曲库顺序（默认顺序播放顺序）；
 * 实现应响应协程取消。
 */
fun interface NbsLibraryScanner {
    /** 返回全部有效条目；挂起到完成或取消。 */
    suspend fun scan(): List<NbsLibraryEntry>
}

/**
 * 递归扫描目录并预先解析有效 NBS 文件，无效文件只记录日志并跳过。
 * 目录不存在时会先创建；结果按文件名（忽略大小写）排序。
 *
 * 已解析的谱面按文件路径 + mtime + 长度缓存复用，未变化的文件刷新时不重读重解析。
 */
class NbsDirectoryLibraryScanner(
    private val directory: Path,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsLibraryScanner {
    private data class FileStamp(val lastModified: Long, val length: Long)

    private val cacheMutex = Mutex()
    private val parseCache = HashMap<Path, Pair<FileStamp, NbsSong>>()

    override suspend fun scan(): List<NbsLibraryEntry> {
        systemFileSystem.createDirectories(directory)
        val files = systemFileSystem.listRecursively(directory)
            .filter { it.name.endsWith(NBS_SUFFIX, ignoreCase = true) }
            .toList()
            .sortedBy { it.name.lowercase() }
        val entries = ArrayList<NbsLibraryEntry>(files.size)
        val seen = HashSet<Path>()
        for (file in files) {
            currentCoroutineContext().ensureActive()
            try {
                entries += NbsLibraryEntry(file, parseSong(file))
                seen += file
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warning(TAG, "parse failed: ${file.name} (${e.message})")
            }
        }
        currentCoroutineContext().ensureActive()
        // 清理已移除文件的缓存
        cacheMutex.withLock { parseCache.keys.retainAll(seen) }
        return entries
    }

    /** 未变化（mtime 与长度一致）的文件直接复用缓存的解析结果 */
    private suspend fun parseSong(file: Path): NbsSong {
        val metadata = systemFileSystem.metadataOrNull(file)
        val stamp = FileStamp(
            lastModified = metadata?.lastModifiedAtMillis ?: 0L,
            length = metadata?.size ?: 0L
        )
        val cached = cacheMutex.withLock { parseCache[file] }
        cached?.let { (cachedStamp, song) ->
            if (cachedStamp == stamp) return song
        }
        val song = NbsParser.parse(file)
        cacheMutex.withLock { parseCache[file] = stamp to song }
        return song
    }
}

/**
 * 按宿主给定的文件路径列表构建曲库，保持给定顺序。
 */
class NbsPathListLibraryScanner(
    private val paths: List<Path>,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsLibraryScanner {
    override suspend fun scan(): List<NbsLibraryEntry> {
        val entries = ArrayList<NbsLibraryEntry>(paths.size)
        for (path in paths) {
            currentCoroutineContext().ensureActive()
            try {
                entries += NbsLibraryEntry(path, NbsParser.parse(path))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warning(TAG, "parse failed: ${path.name} (${e.message})")
            }
        }
        currentCoroutineContext().ensureActive()
        return entries
    }
}
