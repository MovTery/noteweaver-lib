// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.format

/** 解析后的 NBS 谱面。 */
class NbsSong(
    /** 谱面格式版本：0 = 旧格式，1-5 = OpenNBS 版本号。 */
    val version: Int,
    /** 有效 tick 数：最后一个音符所在 tick + 1（头部声明的长度字段被忽略，以此为准）。 */
    val lengthTicks: Int,
    /** 头部声明的层数（含空层）。 */
    val layerCount: Int,
    /** 歌曲名。 */
    val title: String,
    /** 作者名。 */
    val author: String? = null,
    /** 原作者名。 */
    val originalAuthor: String? = null,
    /** 歌曲描述。 */
    val description: String? = null,
    /** 导入来源的 .mid/.schematic 文件名。 */
    val importedFrom: String? = null,
    /** 每秒 tick 数（速度），由头部 tempo/100 得出。 */
    val tempo: Float,
    /** v4+：是否循环播放；更旧谱面恒为 false。 */
    val loop: Boolean,
    /** v4+：最大循环次数，0 = 无限循环。 */
    val maxLoopCount: Int,
    /** v4+：循环回卷的目标 tick。 */
    val loopStartTick: Int,
    /** 含音符的层（键为层下标）；层元数据取自 footer，缺失时用默认值。 */
    val layers: Map<Int, NbsLayer>,
    /** 谱面内声明的自定义乐器。 */
    val customInstruments: List<NbsCustomInstrument>
) {
    /** 谱面用到的 NBS 原版乐器集合。 */
    val usedInstruments: Set<NbsInstrument> by lazy {
        buildSet {
            layers.values.forEach { layer ->
                layer.notes.values.forEach { note ->
                    NbsInstrument.fromId(note.instrument)?.let(::add)
                }
            }
        }
    }

    /** 谱面实际使用的自定义乐器下标集合（instrument 减去 [NbsInstrument.VANILLA_COUNT]）。 */
    val usedCustomInstrumentIndices: Set<Int> by lazy {
        buildSet {
            layers.values.forEach { layer ->
                layer.notes.values.forEach { note ->
                    if (note.instrument >= NbsInstrument.VANILLA_COUNT) {
                        add(note.instrument - NbsInstrument.VANILLA_COUNT)
                    }
                }
            }
        }
    }
}

/** 谱面中的一层，可以理解为一条音轨。 */
class NbsLayer(
    /** 层下标。 */
    val index: Int,
    /** 层名（footer 声明，可能为空串）。 */
    val name: String,
    /** 音量 0-100。 */
    val volume: Int,
    /** 声像 0=左、100=居中、200=右。 */
    val panning: Int,
    /** 该层以 tick 下标为键的音符表。 */
    val notes: Map<Int, NbsNote>
)

/** 单个音符。 */
class NbsNote(
    /**
     * 乐器
     * 0-15 为原版乐器，>=16 指向自定义乐器
     * @see NbsInstrument
     * @see NbsCustomInstrument
     */
    val instrument: Int,
    /** 键位 0-87（33 对应原版音符盒 pitch 0）。 */
    val key: Int,
    /** 音符力度 0-100（v4+；更旧谱面恒为 100）。 */
    val velocity: Int,
    /** 音符声像 0=左、100=居中、200=右（v4+；更旧谱面恒为 100）。 */
    val panning: Int,
    /** 细分音高，单位音分，±1200（v4+；更旧谱面恒为 0）。 */
    val pitchCents: Int
)
