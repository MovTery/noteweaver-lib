// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft

/**
 * 原版 NBS 乐器在 Minecraft assets 索引中的候选资源键；资源键不能进入 core 模型。
 *
 * 主键位 `minecraft/sounds/note/<名>.ogg` 自 1.8.9 起沿用至今；
 * `block/note_block/` 键位是游戏 jar 内路径，仅作布局差异时的兜底候选。
 * 个别音色文件名与索引名不同（如 icechime/chime、xylobone/xylophone），
 * 已在对应分支按优先级排列。
 */
internal object VanillaInstrumentAssets {
    /** 返回该乐器按优先级排列的候选键。 */
    fun keys(instrument: com.movtery.noteweaver.format.NbsInstrument): List<String> =
        when (instrument) {
            com.movtery.noteweaver.format.NbsInstrument.HARP -> keys("harp")
            com.movtery.noteweaver.format.NbsInstrument.BASS -> keys("bass")
            com.movtery.noteweaver.format.NbsInstrument.BASEDRUM -> keys("bd", "basedrum")
            com.movtery.noteweaver.format.NbsInstrument.SNARE -> keys("snare")
            com.movtery.noteweaver.format.NbsInstrument.HAT -> keys("hat")
            com.movtery.noteweaver.format.NbsInstrument.GUITAR -> keys("guitar")
            com.movtery.noteweaver.format.NbsInstrument.FLUTE -> keys("flute")
            com.movtery.noteweaver.format.NbsInstrument.BELL -> keys("bell")
            com.movtery.noteweaver.format.NbsInstrument.CHIME -> keys("icechime", "chime")
            com.movtery.noteweaver.format.NbsInstrument.XYLOPHONE -> keys("xylobone", "xylophone")
            com.movtery.noteweaver.format.NbsInstrument.IRON_XYLOPHONE -> keys("iron_xylophone")
            com.movtery.noteweaver.format.NbsInstrument.COW_BELL -> keys("cow_bell")
            com.movtery.noteweaver.format.NbsInstrument.DIDGERIDOO -> keys("didgeridoo")
            com.movtery.noteweaver.format.NbsInstrument.BIT -> keys("bit")
            com.movtery.noteweaver.format.NbsInstrument.BANJO -> keys("banjo")
            com.movtery.noteweaver.format.NbsInstrument.PLING -> keys("pling")
        }

    private fun keys(noteName: String, indexName: String = noteName): List<String> = listOf(
        "minecraft/sounds/note/$noteName.ogg",
        "minecraft/sounds/block/note_block/$indexName.ogg"
    )
}
