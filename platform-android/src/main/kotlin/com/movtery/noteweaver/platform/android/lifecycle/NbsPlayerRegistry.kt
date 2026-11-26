// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.lifecycle

import com.movtery.noteweaver.audio.NbsPlayState
import com.movtery.noteweaver.audio.NbsPlayer
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 进程级活动播放器注册表，用于 Activity 播放器之间互斥发声。
 */
object NbsPlayerRegistry {
    private val lock = Any()
    private val players = CopyOnWriteArrayList<WeakReference<NbsPlayer>>()

    @JvmStatic
    fun register(player: NbsPlayer) = synchronized(lock) {
        players.removeAll { it.get() == null }
        if (players.none { it.get() === player }) {
            players.add(WeakReference(player))
        }
    }

    @JvmStatic
    fun unregister(player: NbsPlayer) = synchronized(lock) {
        players.removeAll { it.get() == null || it.get() === player }
    }

    /** 暂停除 [current] 外所有正在发声的播放器 */
    @JvmStatic
    fun pauseOthers(current: NbsPlayer) {
        val snapshot = synchronized(lock) {
            players.removeAll { it.get() == null }
            players.mapNotNull { it.get() }
        }
        for (player in snapshot) {
            if (player !== current && player.state.value.playState == NbsPlayState.PLAYING) {
                player.pause()
            }
        }
    }
}
