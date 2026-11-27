// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows

import com.movtery.noteweaver.audio.NbsPlayState
import com.movtery.noteweaver.audio.NbsPlaybackState
import com.movtery.noteweaver.audio.NbsPlayerEngine
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsInstrument
import com.movtery.noteweaver.format.NbsParser
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.sound.InstrumentSound
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlin.time.Duration.Companion.milliseconds

private data class SmokeConfig(
    val song: Path,
    val sounds: Map<Int, Path>,
    val maxSeconds: Long,
    val volume: Float,
    val playSeconds: Long?
)

/**
 * 显式真实声卡 smoke 入口，不属于默认测试。
 * 通过 `--sound <slot>=<file>` 显式提供音源，不绑定 Minecraft provider。
 */
fun main(args: Array<String>) = runBlocking {
    if (args.isEmpty() || "--help" in args) {
        printUsage()
        return@runBlocking
    }
    val config = parseSmokeConfig(args)
    val logger = ConsoleLogger
    val engine = WindowsNbsPlayerFactory.createEngine(
        sampleBank = WindowsNbsPlayerFactory.createSampleBank(logger = logger),
        logger = logger
    )
    try {
        val song = withContext(Dispatchers.IO) { NbsParser.parse(config.song) }
        val resolution = config.toResolution(song)
        logger.info(
            "WindowsSmoke",
            "loaded ${song.title.ifEmpty { config.song.name }}: " +
                "sounds=${resolution.sounds.size}, missing=${resolution.missing.sorted()}"
        )
        engine.setVolume(config.volume)
        engine.load(song, resolution, autoPlay = true)
        if (config.playSeconds != null) {
            engine.runTimedPlayback(config.playSeconds, config.maxSeconds)
        } else {
            val completed = withTimeoutOrNull(config.maxSeconds * 1000) {
                engine.state.first { it.naturalEnded }
            }
            if (completed == null) {
                logger.warning("WindowsSmoke", "timeout after ${config.maxSeconds}s; stopping")
                engine.pause()
            } else {
                logger.info("WindowsSmoke", "natural end: ${completed.currentTick}/${completed.totalTicks} ticks")
            }
        }
    } finally {
        engine.release()
    }
}

private suspend fun NbsPlayerEngine.runTimedPlayback(playSeconds: Long, maxSeconds: Long) {
    val started = awaitState(maxSeconds, "playback and device consumption") {
        it.playState == NbsPlayState.PLAYING && it.playedFrames > 0
    }
    ConsoleLogger.info(
        "WindowsSmoke",
        "timed playback started: tick=${started.currentTick}, frames=${started.playedFrames}"
    )
    delay(playSeconds * 1000)
    val completed = state.value
    check(completed.playState == NbsPlayState.PLAYING || completed.naturalEnded) {
        "timed playback failed: $completed"
    }
    ConsoleLogger.info(
        "WindowsSmoke",
        "timed playback completed: tick=${completed.currentTick}, frames=${completed.playedFrames}"
    )
}

private suspend fun NbsPlayerEngine.awaitState(
    maxSeconds: Long,
    description: String,
    predicate: (NbsPlaybackState) -> Boolean
): NbsPlaybackState = withTimeoutOrNull((maxSeconds * 1000).milliseconds) {
    state.first(predicate)
} ?: error("timeout waiting for $description after ${maxSeconds}s: ${state.value}")

private fun parseSmokeConfig(args: Array<String>): SmokeConfig {
    var song: Path? = null
    var maxSeconds = 60L
    var volume = 0.1f
    var playSeconds: Long? = null
    val sounds = LinkedHashMap<Int, Path>()
    var index = 0
    while (index < args.size) {
        when (val option = args[index]) {
            "--song" -> {
                require(song == null) { "duplicate --song" }
                song = args.valueAfter(option, index).toPath()
                index += 2
            }

            "--sound" -> {
                val mapping = args.valueAfter(option, index)
                val slot = mapping.substringBefore('=', "").toIntOrNull()
                val path = mapping.substringAfter('=', "")
                require(slot != null && slot >= 0 && path.isNotEmpty()) {
                    "--sound requires <slot>=<file>"
                }
                val file = path.toPath()
                require(FileSystem.SYSTEM.metadataOrNull(file)?.isRegularFile == true) {
                    "sound does not exist: $file"
                }
                require(sounds.put(slot, file) == null) { "duplicate sound slot: $slot" }
                index += 2
            }

            "--max-seconds" -> {
                maxSeconds = args.valueAfter(option, index).toLongOrNull() ?: -1L
                require(maxSeconds > 0 && maxSeconds <= Long.MAX_VALUE / 1000) {
                    "--max-seconds must be a positive duration"
                }
                index += 2
            }

            "--play-seconds" -> {
                val seconds = args.valueAfter(option, index).toLongOrNull() ?: -1L
                require(seconds in 1..300) { "--play-seconds must be between 1 and 300" }
                playSeconds = seconds
                index += 2
            }

            "--volume" -> {
                volume = args.valueAfter(option, index).toFloatOrNull() ?: -1f
                require(volume.isFinite() && volume in 0f..1f) {
                    "--volume must be between 0 and 1"
                }
                index += 2
            }

            else -> throw IllegalArgumentException("unknown argument: $option")
        }
    }
    return SmokeConfig(
        song = requireNotNull(song) { "--song is required" },
        sounds = sounds,
        maxSeconds = maxSeconds,
        volume = volume,
        playSeconds = playSeconds
    )
}

private fun SmokeConfig.toResolution(song: NbsSong): SoundResolution {
    val required = buildSet {
        song.usedInstruments.forEach { add(it.id) }
        song.usedCustomInstrumentIndices.forEach { add(NbsInstrument.VANILLA_COUNT + it) }
    }
    return SoundResolution(
        sounds = required.mapNotNull { slot ->
            sounds[slot]?.let { InstrumentSound(slot, it) }
        },
        missing = required - sounds.keys
    )
}

private fun Array<String>.valueAfter(option: String, index: Int): String =
    getOrNull(index + 1) ?: throw IllegalArgumentException("$option requires a value")

private object ConsoleLogger : NoteWeaverLogger {
    override fun info(tag: String, message: String) = println("[$tag] $message")
    override fun warning(tag: String, message: String) = System.err.println("[$tag] $message")
}

private fun printUsage() {
    println(
        """
        NoteWeaver Windows backend smoke (uses a real sound device)
          --song <file.nbs>              required NBS file
          --sound <slot>=<file.ogg>      repeatable instrument mapping (vanilla slots 0-15)
          --max-seconds <seconds>        timeout for playback milestones, default 60
          --volume <0-1>                 master volume, default 0.1
          --play-seconds <seconds>       play continuously for 1-300 seconds, then release

        Missing required slots remain silent. Custom instrument slots are 16 + custom.index.
        """.trimIndent()
    )
}
