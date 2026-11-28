// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.movtery.noteweaver.controller

import okio.Path.Companion.toPath

import com.movtery.noteweaver.NoteWeaverPlaybackMode
import com.movtery.noteweaver.audio.NbsPlayState
import com.movtery.noteweaver.audio.NbsPlaybackState
import com.movtery.noteweaver.audio.NbsPlayer
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.audio.buildTimeline
import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import com.movtery.noteweaver.format.NbsLayer
import com.movtery.noteweaver.format.NbsNote
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.sound.InstrumentSound
import com.movtery.noteweaver.sound.NbsSoundProvider
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

internal fun testSong(title: String, lengthTicks: Int = 4, loop: Boolean = false) = NbsSong(
    version = 5,
    lengthTicks = lengthTicks,
    layerCount = 1,
    title = title,
    tempo = 10f,
    loop = loop,
    maxLoopCount = 0,
    loopStartTick = 0,
    layers = mapOf(
        0 to NbsLayer(0, "", 100, 100, mapOf(0 to NbsNote(0, 45, 100, 100, 0)))
    ),
    customInstruments = emptyList()
)

internal fun testEntry(title: String, loop: Boolean = false) =
    NbsLibraryEntry("library".toPath().resolve("$title.nbs"), testSong(title, loop = loop))

internal class FakeNbsPlayer : NbsPlayer {
    private val _state = MutableStateFlow(NbsPlaybackState())
    override val state: StateFlow<NbsPlaybackState> = _state.asStateFlow()

    val loadAttempts = mutableListOf<String>()
    val loadedSongs = mutableListOf<String>()
    val autoPlayValues = mutableListOf<Boolean>()
    val seekTicks = mutableListOf<Int>()
    val failingSongs = mutableSetOf<String>()
    var playCount = 0
        private set
    var pauseCount = 0
        private set
    var updateStateOnPlayPause = true
    var loopEnabled = false
        private set
    var volume = 1f
        private set
    var effects = MasterEffectsConfig()
        private set
    var released = false
        private set

    class LoadGate {
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
    }

    private val loadGates = mutableMapOf<String, LoadGate>()

    fun gateLoad(title: String): LoadGate = LoadGate().also { loadGates[title] = it }

    override suspend fun load(song: NbsSong, sounds: SoundResolution, autoPlay: Boolean): SongTimeline {
        loadAttempts += song.title
        loadGates.remove(song.title)?.let { gate ->
            gate.started.complete(Unit)
            gate.proceed.await()
        }
        currentCoroutineContext().ensureActive()
        if (song.title in failingSongs) throw IllegalStateException("failed: ${song.title}")
        val timeline = buildTimeline(song, sounds.sounds.associateBy { it.instrument })
        loadedSongs += song.title
        autoPlayValues += autoPlay
        _state.value = NbsPlaybackState(
            playState = if (autoPlay) NbsPlayState.PLAYING else NbsPlayState.STOPPED,
            naturalEnded = false,
            naturalEndSequence = _state.value.naturalEndSequence,
            totalTicks = song.lengthTicks,
            loopEnabled = loopEnabled,
            decodedSamples = sounds.sounds.size,
            totalSamples = sounds.sounds.size + sounds.missing.size
        )
        return timeline
    }

    override fun play() {
        playCount++
        if (updateStateOnPlayPause) {
            _state.value = _state.value.copy(playState = NbsPlayState.PLAYING, naturalEnded = false)
        }
    }

    override fun pause() {
        pauseCount++
        if (updateStateOnPlayPause && _state.value.playState == NbsPlayState.PLAYING) {
            _state.value = _state.value.copy(playState = NbsPlayState.PAUSED)
        }
    }

    override fun seekTick(tick: Int) {
        seekTicks += tick
        _state.value = _state.value.copy(currentTick = tick)
    }

    override fun setLoopEnabled(enabled: Boolean) {
        loopEnabled = enabled
        _state.value = _state.value.copy(loopEnabled = enabled)
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
    }

    override fun setEffects(config: MasterEffectsConfig) {
        effects = config
    }

    override fun release() {
        released = true
    }

    fun finishNaturally() {
        check(_state.value.playState == NbsPlayState.PLAYING)
        _state.value = _state.value.copy(
            playState = NbsPlayState.STOPPED,
            naturalEnded = true,
            naturalEndSequence = _state.value.naturalEndSequence + 1
        )
    }
}

/** 生成一个最小有效 NBS v5 文件字节流，供路径列表来源的真实解析测试使用。 */
internal fun nbsTestBytes(title: String): ByteArray {
    val out = NbsBytes()
    out.i16(0)
    out.u8(5)
    out.u8(16)
    out.i16(1)
    out.i16(1)
    out.str(title)
    out.str("")
    out.str("")
    out.str("")
    out.i16(500)
    out.u8(0)
    out.u8(30)
    out.u8(4)
    repeat(5) { out.i32(0) }
    out.str("")
    out.u8(0)
    out.u8(0)
    out.i16(0)
    out.i16(1)
    out.i16(1)
    out.u8(0)
    out.u8(45)
    out.u8(100)
    out.u8(100)
    out.i16(0)
    out.i16(0)
    out.i16(0)
    out.str("Layer")
    out.u8(0)
    out.u8(100)
    out.u8(100)
    out.u8(0)
    return out.bytes()
}

internal class NbsBytes {
    private val out = ByteArrayOutputStream()

    fun u8(value: Int) {
        out.write(value and 0xFF)
    }

    fun i16(value: Int) {
        u8(value)
        u8(value shr 8)
    }

    fun i32(value: Int) {
        i16(value)
        i16(value shr 16)
    }

    fun str(value: String) {
        val bytes = value.toByteArray(Charsets.ISO_8859_1)
        i32(bytes.size)
        out.write(bytes)
    }

    fun bytes(): ByteArray = out.toByteArray()
}

internal class ControllerFixture(
    testScope: TestScope,
    val entries: List<NbsLibraryEntry>,
    ioDispatcher: CoroutineDispatcher,
    initialMode: NoteWeaverPlaybackMode = NoteWeaverPlaybackMode.SEQUENTIAL,
    soundProvider: NbsSoundProvider = NbsSoundProvider {
        SoundResolution(listOf(InstrumentSound(0, "fake.ogg".toPath())))
    },
    mainDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScope.testScheduler),
    parentScope: CoroutineScope = testScope.backgroundScope
) {
    private val ownedScope = CoroutineScope(
        parentScope.coroutineContext + mainDispatcher
    )
    val player = FakeNbsPlayer()
    val controller = NbsPlayerController(
        player = player,
        soundProvider = soundProvider,
        libraryDirectory = "library".toPath(),
        parentScope = ownedScope,
        // 每次扫描返回快照：生产实现不复用列表实例，同路径刷新才能传播给收集者
        libraryScanner = NbsLibraryScanner { entries.toList() },
        ioDispatcher = ioDispatcher
    )
    val coordinator = NbsPlaybackCoordinator(
        controller = controller,
        parentScope = ownedScope,
        initialMode = initialMode,
        random = Random(7)
    )

    init {
        controller.refreshLibrary()
    }
}
