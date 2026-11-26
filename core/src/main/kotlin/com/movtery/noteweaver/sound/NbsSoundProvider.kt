// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.sound

import com.movtery.noteweaver.format.NbsCustomInstrument
import com.movtery.noteweaver.format.NbsInstrument
import com.movtery.noteweaver.format.NbsSong
import java.io.File

/**
 * 一次谱面装载实际需要的音源清单，不包含谱面声明但未使用的自定义乐器。
 */
data class SoundRequest(
    /** 谱面用到的原版乐器。 */
    val instruments: Set<NbsInstrument>,
    /** 谱面实际使用的自定义乐器（按下标过滤后）。 */
    val customInstruments: List<NbsCustomInstrument>
) {
    companion object {
        /** 从谱面推导请求：原版乐器按使用集合，自定义乐器按实际使用下标。 */
        fun from(song: NbsSong): SoundRequest = SoundRequest(
            instruments = song.usedInstruments,
            customInstruments = song.customInstruments.filter {
                it.index in song.usedCustomInstrumentIndices
            }
        )
    }
}

/** 一个可供解码器读取的乐器音源。 */
data class InstrumentSound(
    /** NBS 音符使用的乐器槽位；自定义乐器为 [NbsInstrument.VANILLA_COUNT] + custom.index。 */
    val instrument: Int,
    /** provider 解析、复用或下载后得到的本地文件。 */
    val file: File
)

/** 一次音源解析的完整结果。 */
data class SoundResolution(
    /** 成功定位的乐器音源。 */
    val sounds: List<InstrumentSound>,
    /** 未能提供音源的乐器槽位；这些音符播放时静音。 */
    val missing: Set<Int> = emptySet()
)

/**
 * 音源提供接口，core 不关心来源。
 */
fun interface NbsSoundProvider {
    /** 为一次装载解析全部请求音源，挂起到全部完成或协程取消 */
    suspend fun resolve(request: SoundRequest): SoundResolution
}
