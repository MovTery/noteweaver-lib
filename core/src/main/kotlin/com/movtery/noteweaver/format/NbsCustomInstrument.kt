// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.format

import com.movtery.noteweaver.sound.NbsSoundProvider

/** 谱面内声明的自定义乐器。 */
class NbsCustomInstrument(
    /** 在自定义乐器表中的下标，对应音符 instrument = [NbsInstrument.VANILLA_COUNT] + 该值。 */
    val index: Int,
    /** 乐器名。 */
    val name: String,
    /**
     * 谱面声明的音源文件路径（相对谱面音频目录）。
     * 如何在真实文件系统中定位该文件由 [NbsSoundProvider] 实现决定。
     */
    val file: String,
    /** 音源基准键位 0~87（默认 45，F#4）。 */
    val key: Int,
    /** 是否为可按下钢琴键的乐器（0/1）。 */
    val pressKey: Int
)
