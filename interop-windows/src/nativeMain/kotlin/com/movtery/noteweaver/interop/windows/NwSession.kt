// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.interop.windows

import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.controller.NbsPlaybackCoordinator
import com.movtery.noteweaver.controller.NbsPlayerController
import com.movtery.noteweaver.controller.NbsPlayerError
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.platform.windows.WindowsNbsPlayerFactory
import com.movtery.noteweaver.provider.minecraft.MinecraftSoundProvider
import com.movtery.noteweaver.provider.minecraft.MinecraftSoundProviderConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okio.Path
import okio.Path.Companion.toPath
import kotlin.concurrent.Volatile

@Volatile
internal var audioSinkFactoryForTest: (() -> NbsAudioSink)? = null

internal class NwSession(
    gameHome: Path,
    libraryDirectory: Path
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val soundProvider = MinecraftSoundProvider(
        initialConfig = MinecraftSoundProviderConfig(gameHome = gameHome)
    )
    private val sampleBank = WindowsNbsPlayerFactory.createSampleBank(
        logger = NoteWeaverLogger.NOOP
    )
    private val player = audioSinkFactoryForTest?.let { factory ->
        WindowsNbsPlayerFactory.createEngine(sampleBank = sampleBank, sink = factory())
    } ?: WindowsNbsPlayerFactory.createEngine(sampleBank = sampleBank)

    val controller = NbsPlayerController(
        player = player,
        soundProvider = soundProvider,
        libraryDirectory = libraryDirectory,
        parentScope = scope
    )
    val coordinator = NbsPlaybackCoordinator(
        controller = controller,
        parentScope = scope
    )

    @Volatile
    var lastError: String = ""

    fun setGameHome(gameHome: Path) {
        soundProvider.updateConfig(MinecraftSoundProviderConfig(gameHome = gameHome))
    }

    /** @see NbsPlayerController.refreshLibraryWith */
    fun loadLibraryPaths(paths: List<Path>) {
        controller.refreshLibraryWith(paths)
    }

    fun errorMessage(): String {
        if (lastError.isNotEmpty()) return lastError
        controller.state.value.error?.let { error ->
            return when (error) {
                is NbsPlayerError.ParseFailed -> "${error.fileName}: ${error.reason}"
                is NbsPlayerError.RefreshFailed -> "${error.directory}: ${error.reason}"
                is NbsPlayerError.LoadFailed -> "${error.fileName}: ${error.reason}"
            }
        }
        return controller.playback.value.error.orEmpty()
    }

    fun close() {
        coordinator.dispose()
        controller.dispose()
        scope.cancel()
        player.release()
    }
}

internal fun String.asValidPath(): Path {
    require(isNotEmpty()) { "path must not be empty" }
    return toPath()
}

internal fun String.asOptionalPath(): Path = toPath()
