// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.nativeSmoke

import com.movtery.noteweaver.audio.LoadCommand
import com.movtery.noteweaver.audio.MixState
import com.movtery.noteweaver.audio.MixerCommandQueue
import com.movtery.noteweaver.audio.MixerLoop
import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.audio.ReleaseCommand
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.audio.buildTimeline
import com.movtery.noteweaver.audio.createMixerHost
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsParser
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.format.NbsLayer
import com.movtery.noteweaver.format.NbsNote
import okio.Path.Companion.toPath
import kotlin.system.exitProcess

private const val POLL_INTERVAL_MS = 50L
private const val MAX_POLLS = 1_200 // 60s 上限，防止异常状态死等

/**
 * Kotlin/Native 冒烟可执行入口：加载谱面并驱动真实混音循环（命令队列 + Worker 宿主），
 * 音源表为空——音符静音，验证的是解析、调度、混音与线程生命周期的全链路。
 *
 * `--song <file.nbs>` 加载真实谱面；缺省时使用内嵌的 2 tick 极短谱面。
 * 进程退出码：0 = 自然结束并干净退出；2 = 超时未完成。
 */
fun main(args: Array<String>) {
    val songPath = args.getOrNull(args.indexOf("--song") + 1).takeIf { "--song" in args }
    val song = if (songPath != null) {
        NbsParser.parse(songPath.toPath())
    } else {
        embeddedSong()
    }
    println("[NativeSmoke] song='${song.title}' ticks=${song.lengthTicks} layers=${song.layerCount}")

    val sink = CountingSink()
    val loop = MixerLoop(
        sink = sink,
        queue = MixerCommandQueue(),
        onState = {},
        configureAudioThread = {},
        logger = NoteWeaverLogger.NOOP
    )
    val host = createMixerHost(loop)
    host.start()
    loop.submit(LoadCommand(buildTimeline(song), emptyMap(), autoPlay = true))

    var polls = 0
    while (loop.core.mixState != MixState.FINISHED && host.isAlive && polls < MAX_POLLS) {
        host.join(POLL_INTERVAL_MS)
        polls++
    }

    loop.submit(ReleaseCommand)
    val exited = host.join(5_000)
    println(
        "[NativeSmoke] state=${loop.core.mixState} exited=$exited " +
            "triggered=${loop.core.triggeredNotes} framesWritten=${sink.writtenFrames} " +
            "framesConsumed=${sink.consumedFrames}"
    )
    if (loop.core.mixState == MixState.FINISHED && exited) return
    exitProcess(2)
}

/** 极短谱面：2 tick、5 tps，单层单音符（无音源即静音）。 */
private fun embeddedSong(): NbsSong = NbsSong(
    version = 5,
    lengthTicks = 2,
    layerCount = 1,
    title = "native-smoke",
    author = null,
    originalAuthor = null,
    description = null,
    importedFrom = null,
    tempo = 5f,
    loop = false,
    maxLoopCount = 0,
    loopStartTick = 0,
    layers = mapOf(
        0 to NbsLayer(
            index = 0,
            name = "layer",
            volume = 100,
            panning = 100,
            notes = mapOf(0 to NbsNote(0, 45, 100, 100, 0))
        )
    ),
    customInstruments = emptyList()
)

/** 立即接受全部写入并按写入量推进消费游标的 fake 设备。 */
private class CountingSink : NbsAudioSink {
    var writtenFrames = 0L
        private set

    override var capacityFrames: Long = SongTimeline.BLOCK_FRAMES * 8L
        private set

    override var started: Boolean = false
        private set

    override val consumedFrames: Long
        get() = writtenFrames

    override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
        writtenFrames += frameCount
        return frameCount
    }

    override fun ensureStarted() {
        started = true
    }

    override fun pause() {
        started = false
    }

    override fun flush() = Unit

    override fun release() {
        started = false
    }
}
