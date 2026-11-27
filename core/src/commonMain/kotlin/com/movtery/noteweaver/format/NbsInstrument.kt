// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.format

import com.movtery.noteweaver.sound.NbsSoundProvider

/**
 * NBS 原版乐器（ID 0-15）。
 *
 * 只承载 NBS 格式语义（乐器 ID 与名称）；具体音源文件和 assets 资源键
 * 由 [NbsSoundProvider] 实现决定，core 不假设任何资源布局。
 */
enum class NbsInstrument(
    /** NBS 格式中的乐器 ID，0-15。 */
    val id: Int,
    /** 原版乐器名称，用于日志和诊断，不是文件路径。 */
    val soundName: String
) {
    HARP(0, "harp"),
    BASS(1, "bass"),
    BASEDRUM(2, "basedrum"),
    SNARE(3, "snare"),
    HAT(4, "hat"),
    GUITAR(5, "guitar"),
    FLUTE(6, "flute"),
    BELL(7, "bell"),
    CHIME(8, "chime"),
    XYLOPHONE(9, "xylophone"),
    IRON_XYLOPHONE(10, "iron_xylophone"),
    COW_BELL(11, "cow_bell"),
    DIDGERIDOO(12, "didgeridoo"),
    BIT(13, "bit"),
    BANJO(14, "banjo"),
    PLING(15, "pling");

    companion object {
        /** 原版乐器数量；谱面音符 instrument >= 该值时指向自定义乐器。 */
        const val VANILLA_COUNT = 16

        /**
         * 旧时代谱面自定义乐器的默认起始槽位
         * （v3 之前原版乐器只到 9），解析旧格式时用于平移自定义乐器。
         */
        const val LEGACY_CUSTOM_INSTRUMENT_FIRST_INDEX = 10

        private val byId = entries.associateBy { it.id }

        /** 按 ID 查找原版乐器；超出 0-15 返回 null（含自定义乐器槽位）。 */
        fun fromId(id: Int): NbsInstrument? = byId[id]
    }
}
