// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import java.util.*

internal actual class MixerCommandQueue actual constructor() {
    private val lock = Object()
    private val commands = ArrayDeque<PlayerCommand>()

    @Volatile
    private var waiting = false

    actual fun enqueue(command: PlayerCommand) {
        synchronized(lock) {
            commands.addLast(command)
            if (waiting) lock.notifyAll()
        }
    }

    actual fun removeMatching(predicate: (PlayerCommand) -> Boolean) {
        synchronized(lock) {
            commands.removeAll(predicate)
        }
    }

    actual fun poll(timeoutMillis: Long): PlayerCommand? {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000
        synchronized(lock) {
            while (true) {
                commands.pollFirst()?.let { return it }
                val remainingNanos = deadline - System.nanoTime()
                if (remainingNanos <= 0) return null
                waiting = true
                try {
                    lock.wait(remainingNanos / 1_000_000, (remainingNanos % 1_000_000).toInt())
                } finally {
                    waiting = false
                }
            }
        }
    }

    actual fun pollNow(): PlayerCommand? {
        synchronized(lock) {
            return commands.pollFirst()
        }
    }

    actual fun stopWaiting() {
        synchronized(lock) {
            if (waiting) lock.notifyAll()
        }
    }
}

internal actual fun createMixerHost(loop: MixerLoop): MixerHost = JvmMixerHost(loop)

private class JvmMixerHost(private val loop: MixerLoop) : MixerHost {
    private val thread = Thread({ loop.run() }, "NbsMixer")

    override fun start() {
        thread.start()
    }

    override val isAlive: Boolean
        get() = thread.isAlive

    override fun join(timeoutMillis: Long): Boolean = try {
        thread.join(timeoutMillis)
        !thread.isAlive
    } catch (_: InterruptedException) {
        false
    }
}
