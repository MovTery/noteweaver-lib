// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.interop.windows

import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.controller.NbsLibraryEntry
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class NwSongDumpEvent(
    /** 时间线内起始帧 */
    @SerialName("f") val f: Long,
    /** 键位 0-87 */
    @SerialName("k") val k: Int,
    /** 自定义乐器基准偏移 */
    @SerialName("s") val s: Int,
    /** 音色槽位 */
    @SerialName("i") val i: Int
)

@Serializable
private data class NwSongDump(
    @SerialName("title") val title: String,
    @SerialName("author") val author: String,
    @SerialName("originalAuthor") val originalAuthor: String,
    @SerialName("description") val description: String,
    @SerialName("importedFrom") val importedFrom: String,
    @SerialName("version") val version: Int,
    @SerialName("lengthTicks") val lengthTicks: Int,
    @SerialName("tempo") val tempo: Float,
    @SerialName("layerCount") val layerCount: Int,
    /** 每 tick 起始帧前缀和，长度 = lengthTicks + 1，末项即整曲帧数 */
    @SerialName("tickFrames") val tickFrames: List<Long>,
    @SerialName("events") val events: List<NwSongDumpEvent>
)

/**
 * 选中谱面的结构 dump（C ABI 与 App 侧 NwSongStructure DTO 一一对应）；
 * 变速谱面的 Tempo Changer 已由时间线烘进 tickFrames。
 */
internal fun buildSongDumpJson(entry: NbsLibraryEntry, timeline: SongTimeline): String {
    val song = entry.song
    val events = buildList {
        for (bucket in timeline.eventsByTick) {
            if (bucket == null) continue
            for (event in bucket) {
                add(
                    NwSongDumpEvent(
                        f = event.frame,
                        k = event.key,
                        s = event.semitoneOffset,
                        i = event.instrument
                    )
                )
            }
        }
    }
    val dump = NwSongDump(
        title = song.title.ifEmpty { entry.file.name },
        author = song.author.orEmpty(),
        originalAuthor = song.originalAuthor.orEmpty(),
        description = song.description.orEmpty(),
        importedFrom = song.importedFrom.orEmpty(),
        version = song.version,
        lengthTicks = timeline.lengthTicks,
        tempo = song.tempo,
        layerCount = song.layers.size,
        tickFrames = timeline.tickFrames.toList(),
        events = events
    )
    return Json.encodeToString(dump)
}
