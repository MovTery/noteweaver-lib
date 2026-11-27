// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsInstrument
import com.movtery.noteweaver.format.NbsParser
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.sound.InstrumentSound
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

private data class SmokeConfig(
    val song: Path,
    val sounds: Map<Int, Path>,
    val maxSeconds: Long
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
        engine.load(song, resolution, autoPlay = true)
        val completed = withTimeoutOrNull(config.maxSeconds * 1000) {
            engine.state.first { it.naturalEnded }
        }
        if (completed == null) {
            logger.warning("WindowsSmoke", "timeout after ${config.maxSeconds}s; stopping")
            engine.pause()
        } else {
            logger.info("WindowsSmoke", "natural end: ${completed.currentTick}/${completed.totalTicks} ticks")
        }
    } finally {
        engine.release()
    }
}

private fun parseSmokeConfig(args: Array<String>): SmokeConfig {
    var song: Path? = null
    var maxSeconds = 60L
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

            else -> throw IllegalArgumentException("unknown argument: $option")
        }
    }
    return SmokeConfig(
        song = requireNotNull(song) { "--song is required" },
        sounds = sounds,
        maxSeconds = maxSeconds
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
          --max-seconds <seconds>        optional timeout, default 60

        Missing required slots remain silent. Custom instrument slots are 16 + custom.index.
        """.trimIndent()
    )
}
