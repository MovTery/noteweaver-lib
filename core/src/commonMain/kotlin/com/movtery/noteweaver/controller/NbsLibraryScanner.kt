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
 */
class NbsDirectoryLibraryScanner(
    private val directory: Path,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsLibraryScanner {
    override suspend fun scan(): List<NbsLibraryEntry> {
        systemFileSystem.createDirectories(directory)
        val files = systemFileSystem.listRecursively(directory)
            .filter { it.name.endsWith(NBS_SUFFIX, ignoreCase = true) }
            .toList()
            .sortedBy { it.name.lowercase() }
        val entries = ArrayList<NbsLibraryEntry>(files.size)
        for (file in files) {
            currentCoroutineContext().ensureActive()
            try {
                entries += NbsLibraryEntry(file, NbsParser.parse(file))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warning(TAG, "parse failed: ${file.name} (${e.message})")
            }
        }
        currentCoroutineContext().ensureActive()
        return entries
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
