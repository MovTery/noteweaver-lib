// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package com.movtery.noteweaver.interop.windows

import com.movtery.noteweaver.NoteWeaverPlaybackMode
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.audio.effects.EchoConfig
import com.movtery.noteweaver.audio.effects.FilterConfig
import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import com.movtery.noteweaver.audio.effects.ReverbConfig
import com.movtery.noteweaver.interop.windows.abi.NW_ERROR
import com.movtery.noteweaver.interop.windows.abi.NW_INVALID_ARGUMENT
import com.movtery.noteweaver.interop.windows.abi.NW_OK
import com.movtery.noteweaver.interop.windows.abi.NwEffects
import com.movtery.noteweaver.interop.windows.abi.NwSnapshot
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.pointed
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKStringFromUtf8
import kotlinx.cinterop.value
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okio.Path
import kotlin.experimental.ExperimentalNativeApi

@CName("nw_abi_version")
fun nwAbiVersion(): UInt = 1u

@CName("nw_session_create")
fun nwSessionCreate(
    gameHome: CPointer<ByteVar>?,
    libraryDirectory: CPointer<ByteVar>?,
    errorBuffer: CPointer<ByteVar>?,
    errorCapacity: Int
): COpaquePointer? = try {
    val gameHomePath = requireNotNull(gameHome) { "game_home is required" }
        .toKStringFromUtf8().asOptionalPath()
    val libraryPath = requireNotNull(libraryDirectory) { "library_directory is required" }
        .toKStringFromUtf8().asValidPath()
    StableRef.create(NwSession(gameHomePath, libraryPath)).asCPointer()
} catch (e: Exception) {
    copyUtf8(e.message ?: e::class.simpleName.orEmpty(), errorBuffer, errorCapacity)
    null
}

@CName("nw_session_destroy")
fun nwSessionDestroy(session: COpaquePointer?) {
    if (session == null) return
    val ref = session.asStableRef<NwSession>()
    try {
        ref.get().close()
    } finally {
        ref.dispose()
    }
}

@CName("nw_set_game_home")
fun nwSetGameHome(session: COpaquePointer?, gameHome: CPointer<ByteVar>?): Int = command(session) {
    val path = requireNotNull(gameHome) { "game_home is required" }
        .toKStringFromUtf8().asOptionalPath()
    it.setGameHome(path)
}

@CName("nw_refresh_library")
fun nwRefreshLibrary(session: COpaquePointer?): Int = command(session) { it.coordinator.refreshLibrary() }

@CName("nw_load_library_paths")
fun nwLoadLibraryPaths(
    session: COpaquePointer?,
    pathsJson: CPointer<ByteVar>?,
    errorBuffer: CPointer<ByteVar>?,
    errorCapacity: Int
): Int = try {
    val json = requireNotNull(pathsJson) { "paths_json is required" }.toKStringFromUtf8()
    val paths = parsePathsJson(json)
    command(session) { it.loadLibraryPaths(paths) }
} catch (e: Exception) {
    val message = e.message ?: e::class.simpleName.orEmpty()
    session?.asStableRef<NwSession>()?.get()?.let { it.lastError = message }
    copyUtf8(message, errorBuffer, errorCapacity)
    NW_ERROR
}

@CName("nw_select_song")
fun nwSelectSong(session: COpaquePointer?, index: Int): Int = command(session) {
    val entry = it.controller.state.value.library.getOrNull(index)
        ?: throw IllegalArgumentException("song index out of range: $index")
    it.coordinator.selectSong(entry)
}

@CName("nw_play_pause")
fun nwPlayPause(session: COpaquePointer?): Int = command(session) { it.coordinator.playPause() }

@CName("nw_play")
fun nwPlay(session: COpaquePointer?): Int = command(session) { it.coordinator.play() }

@CName("nw_pause")
fun nwPause(session: COpaquePointer?): Int = command(session) { it.coordinator.pause() }

@CName("nw_replay")
fun nwReplay(session: COpaquePointer?): Int = command(session) { it.coordinator.replay() }

@CName("nw_previous_song")
fun nwPreviousSong(session: COpaquePointer?): Int = command(session) { it.coordinator.previousSong() }

@CName("nw_next_song")
fun nwNextSong(session: COpaquePointer?): Int = command(session) { it.coordinator.nextSong() }

@CName("nw_seek_tick")
fun nwSeekTick(session: COpaquePointer?, tick: Int): Int = command(session) {
    require(tick >= 0) { "tick must be non-negative" }
    it.coordinator.seekTick(tick)
}

@CName("nw_set_playback_mode")
fun nwSetPlaybackMode(session: COpaquePointer?, mode: Int): Int = command(session) {
    val playbackMode = NoteWeaverPlaybackMode.entries.getOrNull(mode)
        ?: throw IllegalArgumentException("unknown playback mode: $mode")
    it.coordinator.setPlaybackMode(playbackMode)
}

@CName("nw_set_volume")
fun nwSetVolume(session: COpaquePointer?, volume: Float): Int = command(session) {
    require(volume.isFinite() && volume in 0f..1f) { "volume must be between 0 and 1" }
    it.coordinator.setVolume(volume)
}

@CName("nw_set_output_device")
fun nwSetOutputDevice(session: COpaquePointer?, deviceId: CPointer<ByteVar>?): Int = command(session) {
    val id = requireNotNull(deviceId) { "device_id is required" }.toKStringFromUtf8()
    it.setOutputDevice(id)
}

@CName("nw_clear_error")
fun nwClearError(session: COpaquePointer?): Int = command(session) { it.coordinator.clearError() }

@CName("nw_get_snapshot")
fun nwGetSnapshot(session: COpaquePointer?, snapshot: CPointer<NwSnapshot>?): Int = command(session) {
    val output = requireNotNull(snapshot) { "snapshot is required" }
    require(output.pointed.struct_size == sizeOf<NwSnapshot>().toUInt()) { "invalid NwSnapshot struct_size" }
    val controller = it.controller.state.value
    val playback = it.controller.playback.value
    val coordinator = it.coordinator.state.value
    val timeline = controller.timeline
    val result = output.pointed
    result.play_state = playback.playState.ordinal
    result.playback_mode = coordinator.playbackMode.ordinal
    result.is_refreshing = controller.isRefreshing.asCBoolean()
    result.is_loading = (controller.loadingFile != null).asCBoolean()
    result.selected_index = controller.library.indexOfFirst { entry -> entry.file == controller.selectedEntry?.file }
    result.loading_index = controller.library.indexOfFirst { entry -> entry.file == controller.loadingFile }
    result.library_count = controller.library.size
    result.current_tick = playback.currentTick
    result.total_ticks = playback.totalTicks
    result.sample_rate = SongTimeline.OUTPUT_RATE
    result.decoded_samples = playback.decodedSamples
    result.total_samples = playback.totalSamples
    result.resolved_samples = controller.soundResolution?.sounds?.size ?: 0
    result.missing_samples = controller.soundResolution?.missing?.size ?: 0
    result.has_error = it.errorMessage().isNotEmpty().asCBoolean()
    result.play_requested = coordinator.playRequested.asCBoolean()
    result.loop_enabled = playback.loopEnabled.asCBoolean()
    result.played_frames = playback.playedFrames
    result.duration_frames = timeline?.frameOfTick(timeline.lengthTicks) ?: 0L
    result.natural_end_sequence = playback.naturalEndSequence
    result.volume = controller.volume
    result.reserved = 0
}

@CName("nw_get_effects")
fun nwGetEffects(session: COpaquePointer?, effects: CPointer<NwEffects>?): Int = command(session) {
    val output = requireNotNull(effects) { "effects is required" }
    require(output.pointed.struct_size == sizeOf<NwEffects>().toUInt()) { "invalid NwEffects struct_size" }
    val config = it.controller.state.value.effects
    val result = output.pointed
    result.filter_enabled = config.filter.enabled.asCBoolean()
    result.lowpass_hz = config.filter.lowpassHz
    result.highpass_hz = config.filter.highpassHz
    result.echo_enabled = config.echo.enabled.asCBoolean()
    result.echo_delay_ms = config.echo.delayMs
    result.echo_feedback = config.echo.feedback
    result.echo_wet = config.echo.wet
    result.reverb_enabled = config.reverb.enabled.asCBoolean()
    result.reverb_room_size = config.reverb.roomSize
    result.reverb_damping = config.reverb.damping
    result.reverb_wet = config.reverb.wet
}

@CName("nw_set_effects")
fun nwSetEffects(session: COpaquePointer?, effects: CPointer<NwEffects>?): Int = command(session) {
    val input = requireNotNull(effects) { "effects is required" }.pointed
    require(input.struct_size == sizeOf<NwEffects>().toUInt()) { "invalid NwEffects struct_size" }
    require(input.lowpass_hz.isPositiveFinite() && input.highpass_hz.isPositiveFinite()) {
        "filter frequencies must be finite and positive"
    }
    require(input.echo_delay_ms.isFinite() && input.echo_delay_ms >= 0f) { "invalid echo delay" }
    require(input.echo_feedback.isFinite() && input.echo_feedback in 0f..0.9f) { "invalid echo feedback" }
    require(input.echo_wet.isUnitInterval() && input.reverb_wet.isUnitInterval()) { "invalid wet mix" }
    require(input.reverb_room_size.isUnitInterval() && input.reverb_damping.isUnitInterval()) {
        "invalid reverb parameters"
    }
    it.coordinator.setEffects(
        MasterEffectsConfig(
            filter = FilterConfig(
                enabled = input.filter_enabled != 0,
                lowpassHz = input.lowpass_hz,
                highpassHz = input.highpass_hz
            ),
            echo = EchoConfig(
                enabled = input.echo_enabled != 0,
                delayMs = input.echo_delay_ms,
                feedback = input.echo_feedback,
                wet = input.echo_wet
            ),
            reverb = ReverbConfig(
                enabled = input.reverb_enabled != 0,
                roomSize = input.reverb_room_size,
                damping = input.reverb_damping,
                wet = input.reverb_wet
            )
        )
    )
}

@CName("nw_copy_library_title")
fun nwCopyLibraryTitle(session: COpaquePointer?, index: Int, output: CPointer<ByteVar>?, capacity: Int): Int =
    copyString(session, output, capacity) {
        val entry = it.controller.state.value.library.getOrNull(index)
            ?: throw IllegalArgumentException("song index out of range: $index")
        entry.song.title.ifEmpty { entry.file.name }
    }

@CName("nw_copy_library_author")
fun nwCopyLibraryAuthor(session: COpaquePointer?, index: Int, output: CPointer<ByteVar>?, capacity: Int): Int =
    copyString(session, output, capacity) {
        val entry = it.controller.state.value.library.getOrNull(index)
            ?: throw IllegalArgumentException("song index out of range: $index")
        entry.song.author.orEmpty()
    }

@CName("nw_copy_library_path")
fun nwCopyLibraryPath(session: COpaquePointer?, index: Int, output: CPointer<ByteVar>?, capacity: Int): Int =
    copyString(session, output, capacity) {
        it.controller.state.value.library.getOrNull(index)?.file?.toString()
            ?: throw IllegalArgumentException("song index out of range: $index")
    }

@CName("nw_library_entry_specs")
fun nwLibraryEntrySpecs(
    session: COpaquePointer?,
    index: Int,
    lengthTicks: CPointer<IntVar>?,
    tempo: CPointer<FloatVar>?
): Int = command(session) {
    val song = it.controller.state.value.library.getOrNull(index)?.song
        ?: throw IllegalArgumentException("song index out of range: $index")
    if (lengthTicks != null) lengthTicks.pointed.value = song.lengthTicks
    if (tempo != null) tempo.pointed.value = song.tempo
}

@CName("nw_copy_selected_title")
fun nwCopySelectedTitle(session: COpaquePointer?, output: CPointer<ByteVar>?, capacity: Int): Int =
    copyString(session, output, capacity) {
        val entry = it.controller.state.value.selectedEntry
        if (entry == null) "" else entry.song.title.ifEmpty { entry.file.name }
    }

@CName("nw_copy_selected_author")
fun nwCopySelectedAuthor(session: COpaquePointer?, output: CPointer<ByteVar>?, capacity: Int): Int =
    copyString(session, output, capacity) { it.controller.state.value.selectedEntry?.song?.author.orEmpty() }

@CName("nw_copy_song_json")
fun nwCopySongJson(session: COpaquePointer?, output: CPointer<ByteVar>?, capacity: Int): Int =
    copyString(session, output, capacity) {
        val state = it.controller.state.value
        val entry = state.selectedEntry ?: return@copyString ""
        val timeline = state.timeline ?: return@copyString ""
        buildSongDumpJson(entry, timeline)
    }

@CName("nw_copy_error")
fun nwCopyError(session: COpaquePointer?, output: CPointer<ByteVar>?, capacity: Int): Int =
    copyString(session, output, capacity) { it.errorMessage() }

@CName("nw_copy_output_devices_json")
fun nwCopyOutputDevicesJson(session: COpaquePointer?, output: CPointer<ByteVar>?, capacity: Int): Int =
    copyString(session, output, capacity) { it.outputDevicesJson() }

private inline fun command(session: COpaquePointer?, block: (NwSession) -> Unit): Int {
    if (session == null) return NW_INVALID_ARGUMENT
    return try {
        val stableSession = session.asStableRef<NwSession>().get()
        stableSession.lastError = ""
        block(stableSession)
        NW_OK
    } catch (e: Exception) {
        session.asStableRef<NwSession>().get().lastError = e.message ?: e::class.simpleName.orEmpty()
        NW_ERROR
    }
}

private inline fun copyString(
    session: COpaquePointer?,
    output: CPointer<ByteVar>?,
    capacity: Int,
    value: (NwSession) -> String
): Int {
    if (session == null) return NW_INVALID_ARGUMENT
    return try {
        copyUtf8(value(session.asStableRef<NwSession>().get()), output, capacity)
    } catch (e: Exception) {
        session.asStableRef<NwSession>().get().lastError = e.message ?: e::class.simpleName.orEmpty()
        NW_ERROR
    }
}

private fun copyUtf8(value: String, output: CPointer<ByteVar>?, capacity: Int): Int {
    if (capacity < 0 || (output == null && capacity != 0)) return NW_INVALID_ARGUMENT
    val bytes = value.encodeToByteArray()
    if (output == null || capacity <= bytes.size) {
        if (output != null && capacity > 0) output[0] = 0
        return bytes.size
    }
    for (index in bytes.indices) output[index] = bytes[index]
    output[bytes.size] = 0
    return bytes.size
}

private fun Boolean.asCBoolean(): Int = if (this) 1 else 0
private fun Float.isPositiveFinite(): Boolean = isFinite() && this > 0f
private fun Float.isUnitInterval(): Boolean = isFinite() && this in 0f..1f

/** 解析 UTF-8 JSON 字符串数组为路径列表;空数组合法（清空曲库），空字符串路径报错。 */
private fun parsePathsJson(json: String): List<Path> =
    Json.parseToJsonElement(json).jsonArray
        .map { element -> element.jsonPrimitive.content.asValidPath() }
