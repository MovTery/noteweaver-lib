// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.lifecycle

import com.movtery.noteweaver.audio.NbsPlayState
import com.movtery.noteweaver.audio.NbsPlayer
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * 进程级活动播放器注册表，用于 Activity 播放器之间互斥发声。
 */
object NbsPlayerRegistry {
    private val lock = Any()
    private val players = CopyOnWriteArrayList<WeakReference<NbsPlayer>>()
    private val claims = java.util.WeakHashMap<NbsPlayer, Long>()
    private val tokenCounter = AtomicLong(0L)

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
        claims.remove(player)
    }

    /**
     * 声明一次独占播放请求
     *
     * 未声明令牌的播放器视为最旧（令牌 0），会被任何已声明者裁决暂停。
     * @return 返回仲裁令牌
     */
    @JvmStatic
    fun claimExclusive(player: NbsPlayer): Long = synchronized(lock) {
        players.removeAll { it.get() == null }
        if (players.none { it.get() === player }) {
            players.add(WeakReference(player))
        }
        val token = tokenCounter.incrementAndGet()
        claims[player] = token
        token
    }

    /**
     * 暂停除 [current] 外所有正在发声的播放器。
     * @param currentToken [current] 经 [claimExclusive] 取得的令牌
     */
    @JvmStatic
    fun pauseOthers(current: NbsPlayer, currentToken: Long) {
        val snapshot = synchronized(lock) {
            players.removeAll { it.get() == null }
            players.mapNotNull { it.get() }
        }
        for (player in snapshot) {
            if (player === current) continue
            if (player.state.value.playState != NbsPlayState.PLAYING) continue
            val otherToken = synchronized(lock) { claims[player] ?: 0L }
            if (otherToken > currentToken) continue // 更新的播放请求获胜，这里不动它
            player.pause()
        }
    }
}
