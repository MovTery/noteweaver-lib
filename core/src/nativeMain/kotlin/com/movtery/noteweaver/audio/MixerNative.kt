// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class
)

package com.movtery.noteweaver.audio

import kotlinx.cinterop.Arena
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.CLOCK_REALTIME
import platform.posix.ETIMEDOUT
import platform.posix.clock_gettime
import platform.posix.pthread_cond_broadcast
import platform.posix.pthread_cond_init
import platform.posix.pthread_cond_timedwait
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_unlock
import platform.posix.timespec
import platform.posix.usleep
import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.time.TimeSource

internal actual class MixerCommandQueue actual constructor() {
    private val arena = Arena()
    private val mutex = arena.alloc<LongVar>()
    private val cond = arena.alloc<LongVar>()
    private val commands = ArrayDeque<PlayerCommand>()

    init {
        pthread_mutex_init(mutex.ptr, null)
        pthread_cond_init(cond.ptr, null)
    }

    actual fun enqueue(command: PlayerCommand) {
        pthread_mutex_lock(mutex.ptr)
        commands.addLast(command)
        pthread_cond_broadcast(cond.ptr)
        pthread_mutex_unlock(mutex.ptr)
    }

    actual fun removeMatching(predicate: (PlayerCommand) -> Boolean) {
        pthread_mutex_lock(mutex.ptr)
        commands.removeAll(predicate)
        pthread_mutex_unlock(mutex.ptr)
    }

    actual fun poll(timeoutMillis: Long): PlayerCommand? {
        pthread_mutex_lock(mutex.ptr)
        try {
            while (true) {
                commands.removeFirstOrNull()?.let { return it }
                if (timeoutMillis <= 0L) return null
                val result = memScoped {
                    val ts = alloc<timespec>()
                    clock_gettime(CLOCK_REALTIME, ts.ptr)
                    ts.tv_sec += (timeoutMillis / 1_000).toInt()
                    ts.tv_nsec += ((timeoutMillis % 1_000) * 1_000_000).toInt()
                    if (ts.tv_nsec >= 1_000_000_000) {
                        ts.tv_sec += 1
                        ts.tv_nsec -= 1_000_000_000
                    }
                    pthread_cond_timedwait(cond.ptr, mutex.ptr, ts.ptr)
                }
                if (result == ETIMEDOUT) return null
                // 条件变量允许虚假唤醒；回到循环头重查队列
            }
        } finally {
            pthread_mutex_unlock(mutex.ptr)
        }
    }

    actual fun pollNow(): PlayerCommand? {
        pthread_mutex_lock(mutex.ptr)
        val command = commands.removeFirstOrNull()
        pthread_mutex_unlock(mutex.ptr)
        return command
    }

    actual fun stopWaiting() {
        pthread_mutex_lock(mutex.ptr)
        pthread_cond_broadcast(cond.ptr)
        pthread_mutex_unlock(mutex.ptr)
    }
}

internal actual fun createMixerHost(loop: MixerLoop): MixerHost = NativeMixerHost(loop)

@OptIn(ObsoleteWorkersApi::class)
private class NativeMixerHost(loop: MixerLoop) : MixerHost {
    private val done = AtomicInt(0)
    private val worker = Worker.start(name = "NbsMixer")

    init {
        worker.execute(
            mode = TransferMode.SAFE,
            producer = { Pair(loop, done) },
            job = { (loop, done) ->
                loop.run()
                done.store(1)
            },
        )
    }

    override fun start() {
        // Worker 在创建任务时已启动
    }

    override val isAlive: Boolean
        get() = done.load() == 0

    override fun join(timeoutMillis: Long): Boolean {
        val mark = TimeSource.Monotonic.markNow()
        while (mark.elapsedNow().inWholeMilliseconds < timeoutMillis) {
            if (!isAlive) return true
            usleep(10_000u)
        }
        return !isAlive
    }
}
