// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver

/** 队列播放模式；持久化由接入端负责。 */
enum class NoteWeaverPlaybackMode {
    /** 顺序播放，自然结束到列表末尾后停止。 */
    SEQUENTIAL,

    /** 随机播放，支持回退与前进历史。 */
    SHUFFLE,

    /** 自然结束后重播当前曲目。 */
    REPEAT_ONE,

    /** 使用 NBS 谱面声明的曲内循环。 */
    SONG_LOOP;

    fun next(): NoteWeaverPlaybackMode = entries[(ordinal + 1) % entries.size]
}
