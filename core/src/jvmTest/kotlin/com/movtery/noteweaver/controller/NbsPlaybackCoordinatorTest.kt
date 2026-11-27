// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.movtery.noteweaver.controller

import com.movtery.noteweaver.NoteWeaverPlaybackMode
import com.movtery.noteweaver.audio.NbsPlayState
import com.movtery.noteweaver.audio.effects.EchoConfig
import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import org.junit.Test
import java.io.File

class NbsPlaybackCoordinatorTest {

    @Test
    fun `sequential natural end advances then stops at library end`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()

        fixture.player.finishNaturally()
        advanceUntilIdle()

        assertEquals("B", fixture.controller.state.value.selectedSong?.title)
        assertEquals(NbsPlayState.PLAYING, fixture.controller.playback.value.playState)
        assertTrue(fixture.coordinator.state.value.playRequested)

        fixture.player.finishNaturally()
        advanceUntilIdle()

        assertEquals("B", fixture.controller.state.value.selectedSong?.title)
        assertEquals(NbsPlayState.STOPPED, fixture.controller.playback.value.playState)
        assertFalse(fixture.coordinator.state.value.playRequested)
    }

    @Test
    fun `manual next and previous wrap around the library`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()

        fixture.coordinator.nextSong()
        advanceUntilIdle()
        assertEquals("B", fixture.controller.state.value.selectedSong?.title)

        fixture.coordinator.nextSong()
        advanceUntilIdle()
        assertEquals("A", fixture.controller.state.value.selectedSong?.title)

        fixture.coordinator.previousSong()
        advanceUntilIdle()
        assertEquals("B", fixture.controller.state.value.selectedSong?.title)
    }

    @Test
    fun `shuffle visits each entry and navigates history in both directions`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"), testEntry("C"))
        val fixture = ControllerFixture(
            this,
            entries,
            UnconfinedTestDispatcher(testScheduler),
            initialMode = NoteWeaverPlaybackMode.SHUFFLE
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()

        fixture.coordinator.nextSong()
        advanceUntilIdle()
        val second = fixture.controller.state.value.selectedSong!!.title
        fixture.coordinator.nextSong()
        advanceUntilIdle()
        val third = fixture.controller.state.value.selectedSong!!.title

        assertEquals(setOf("A", "B", "C"), setOf("A", second, third))

        fixture.coordinator.previousSong()
        advanceUntilIdle()
        assertEquals(second, fixture.controller.state.value.selectedSong?.title)
        fixture.coordinator.previousSong()
        advanceUntilIdle()
        assertEquals("A", fixture.controller.state.value.selectedSong?.title)
        fixture.coordinator.nextSong()
        advanceUntilIdle()
        assertEquals(second, fixture.controller.state.value.selectedSong?.title)
    }

    @Test
    fun `shuffle natural end selects another song and keeps playing`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"), testEntry("C"))
        val fixture = ControllerFixture(
            this,
            entries,
            UnconfinedTestDispatcher(testScheduler),
            initialMode = NoteWeaverPlaybackMode.SHUFFLE
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()

        fixture.player.finishNaturally()
        advanceUntilIdle()

        assertTrue(fixture.controller.state.value.selectedSong!!.title != "A")
        assertEquals(NbsPlayState.PLAYING, fixture.controller.playback.value.playState)
        assertTrue(fixture.coordinator.state.value.playRequested)
    }

    @Test
    fun `repeat one replays the selected song after natural end`() = runTest {
        val entry = testEntry("A")
        val fixture = ControllerFixture(
            this,
            listOf(entry),
            UnconfinedTestDispatcher(testScheduler),
            initialMode = NoteWeaverPlaybackMode.REPEAT_ONE
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(entry)
        advanceUntilIdle()
        val playsBefore = fixture.player.playCount

        fixture.player.finishNaturally()
        advanceUntilIdle()

        assertEquals("A", fixture.controller.state.value.selectedSong?.title)
        assertEquals(playsBefore + 1, fixture.player.playCount)
        assertTrue(fixture.player.seekTicks.contains(0))
        assertEquals(NbsPlayState.PLAYING, fixture.controller.playback.value.playState)
    }

    @Test
    fun `song loop applies loop flag without advancing on natural end`() = runTest {
        val entries = listOf(testEntry("A", loop = true), testEntry("B"))
        val fixture = ControllerFixture(
            this,
            entries,
            UnconfinedTestDispatcher(testScheduler),
            initialMode = NoteWeaverPlaybackMode.SONG_LOOP
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()
        assertTrue(fixture.player.loopEnabled)

        fixture.player.finishNaturally()
        advanceUntilIdle()

        assertEquals("A", fixture.controller.state.value.selectedSong?.title)
        assertFalse(fixture.coordinator.state.value.playRequested)
        assertEquals(NbsPlayState.STOPPED, fixture.controller.playback.value.playState)
    }

    @Test
    fun `automatic advance retries failures only up to library size`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"), testEntry("C"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        fixture.player.failingSongs += setOf("B", "C")
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()

        fixture.player.finishNaturally()
        advanceUntilIdle()

        assertEquals(listOf("A", "B", "C"), fixture.player.loadAttempts)
        assertTrue(fixture.controller.state.value.error is NbsPlayerError.LoadFailed)
        assertFalse(fixture.coordinator.state.value.playRequested)
    }

    @Test
    fun `pause during automatic load prevents stale callback from playing`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        val gate = fixture.player.gateLoad("B")
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()
        val playsBefore = fixture.player.playCount
        fixture.player.finishNaturally()
        advanceUntilIdle()
        gate.started.await()

        fixture.coordinator.playPause()
        advanceUntilIdle()
        gate.proceed.complete(Unit)
        advanceUntilIdle()

        assertEquals("B", fixture.controller.state.value.selectedSong?.title)
        assertEquals(playsBefore, fixture.player.playCount)
        assertEquals(NbsPlayState.STOPPED, fixture.controller.playback.value.playState)
        assertFalse(fixture.coordinator.state.value.playRequested)
    }

    @Test
    fun `playPause uses play intent before playing state is published`() = runTest {
        val entry = testEntry("A")
        val fixture = ControllerFixture(
            this, listOf(entry), UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        fixture.player.updateStateOnPlayPause = false

        fixture.coordinator.selectSong(entry)
        advanceUntilIdle()
        assertEquals(1, fixture.player.playCount)
        assertEquals(NbsPlayState.STOPPED, fixture.controller.playback.value.playState)
        assertTrue(fixture.coordinator.state.value.playRequested)

        fixture.coordinator.playPause()
        advanceUntilIdle()

        assertEquals(1, fixture.player.playCount)
        assertEquals(1, fixture.player.pauseCount)
        assertFalse(fixture.coordinator.state.value.playRequested)
    }

    @Test
    fun `pause during first load does not restart selection or autoPlay`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        val gate = fixture.player.gateLoad("A")
        fixture.coordinator.playPause()
        advanceUntilIdle()
        gate.started.await()

        fixture.coordinator.playPause()
        advanceUntilIdle()
        assertEquals(listOf("A"), fixture.player.loadAttempts)
        assertFalse(fixture.coordinator.state.value.playRequested)

        gate.proceed.complete(Unit)
        advanceUntilIdle()
        assertEquals("A", fixture.controller.state.value.selectedSong?.title)
        assertEquals(0, fixture.player.playCount)
        assertEquals(NbsPlayState.STOPPED, fixture.controller.playback.value.playState)
    }

    @Test
    fun `next during pending load advances from pending selection`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"), testEntry("C"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()
        val gate = fixture.player.gateLoad("B")

        fixture.coordinator.nextSong()
        advanceUntilIdle()
        gate.started.await()
        fixture.coordinator.nextSong()
        advanceUntilIdle()

        assertEquals(listOf("A", "B", "C"), fixture.player.loadAttempts)
        assertEquals("C", fixture.controller.state.value.selectedSong?.title)
        gate.proceed.complete(Unit)
    }

    @Test
    fun `shuffle automatic failures do not repeat candidates in one round`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"), testEntry("C"))
        val fixture = ControllerFixture(
            this,
            entries,
            UnconfinedTestDispatcher(testScheduler),
            initialMode = NoteWeaverPlaybackMode.SHUFFLE
        )
        advanceUntilIdle()
        fixture.player.failingSongs += setOf("B", "C")
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()

        fixture.player.finishNaturally()
        advanceUntilIdle()

        val automaticAttempts = fixture.player.loadAttempts.drop(1)
        assertEquals(2, automaticAttempts.size)
        assertEquals(setOf("B", "C"), automaticAttempts.toSet())
        assertFalse(fixture.coordinator.state.value.playRequested)
    }

    @Test
    fun `natural end sequence survives state flow conflation`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fixture = ControllerFixture(
            this,
            entries,
            dispatcher,
            mainDispatcher = dispatcher,
            parentScope = this
        )
        advanceUntilIdle()
        fixture.player.updateStateOnPlayPause = false
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()
        assertEquals(NbsPlayState.STOPPED, fixture.controller.playback.value.playState)

        // 收集者运行前连续发布 PLAYING 和自然 STOPPED，StateFlow 可以只交付后者。
        fixture.player.updateStateOnPlayPause = true
        fixture.player.play()
        fixture.player.finishNaturally()
        advanceUntilIdle()

        assertEquals("B", fixture.controller.state.value.selectedSong?.title)
        assertEquals(NbsPlayState.PLAYING, fixture.controller.playback.value.playState)
        fixture.coordinator.dispose()
        fixture.controller.dispose()
    }

    @Test
    fun `disposed coordinator ignores natural end`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(entries[0])
        advanceUntilIdle()

        fixture.coordinator.dispose()
        fixture.player.finishNaturally()
        advanceUntilIdle()

        assertEquals("A", fixture.controller.state.value.selectedSong?.title)
        assertFalse(fixture.coordinator.state.value.playRequested)
    }

    @Test
    fun `volume effects and play pause have a single state owner`() = runTest {
        val entry = testEntry("A")
        val fixture = ControllerFixture(
            this, listOf(entry), UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        val effects = MasterEffectsConfig(echo = EchoConfig(enabled = true))

        fixture.coordinator.setVolume(1.5f)
        fixture.coordinator.setEffects(effects)
        fixture.coordinator.playPause()
        advanceUntilIdle()

        assertEquals(1f, fixture.controller.state.value.volume)
        assertEquals(1f, fixture.player.volume)
        assertEquals(effects, fixture.controller.state.value.effects)
        assertEquals(effects, fixture.player.effects)
        assertEquals("A", fixture.controller.state.value.selectedSong?.title)
        assertEquals(NbsPlayState.PLAYING, fixture.controller.playback.value.playState)

        fixture.coordinator.playPause()
        advanceUntilIdle()
        assertEquals(NbsPlayState.PAUSED, fixture.controller.playback.value.playState)
        assertFalse(fixture.coordinator.state.value.playRequested)
        assertNotNull(fixture.controller.state.value.timeline)
    }

    @Test
    fun `selection completing after switching to shuffle joins the session`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"), testEntry("C"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()

        // 顺序模式选 B，装载挂起期间切入 SHUFFLE
        val gate = fixture.player.gateLoad("B")
        fixture.coordinator.selectSong(entries[1])
        advanceUntilIdle()
        assertNotNull(fixture.controller.state.value.loadingFile)
        fixture.coordinator.setPlaybackMode(NoteWeaverPlaybackMode.SHUFFLE)
        advanceUntilIdle()

        gate.proceed.complete(Unit)
        advanceUntilIdle()
        assertEquals("B", fixture.controller.state.value.selectedSong?.title)

        // B 已补记为已播：连续下一曲只抽其余曲目，不再立即重复 B
        val drawn = mutableSetOf<String>()
        repeat(2) {
            fixture.coordinator.nextSong()
            advanceUntilIdle()
            drawn += fixture.controller.state.value.selectedSong!!.title
        }
        assertEquals(setOf("A", "C"), drawn)
    }

    @Test
    fun `shuffle session refreshes same-path entries after library reload`() = runTest {
        val library = mutableListOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this,
            library,
            UnconfinedTestDispatcher(testScheduler),
            initialMode = NoteWeaverPlaybackMode.SHUFFLE
        )
        advanceUntilIdle()
        fixture.coordinator.selectSong(library[0])
        advanceUntilIdle()

        // 同路径谱面内容刷新：曲库重新扫描得到新实例
        library[0] = NbsLibraryEntry("library".toPath().resolve("A.nbs"), testSong("A2"))
        library[1] = NbsLibraryEntry("library".toPath().resolve("B.nbs"), testSong("B2"))
        fixture.controller.refreshLibrary()
        advanceUntilIdle()

        // bag 与 history 中的旧快照都被替换，装载的是新谱面
        fixture.coordinator.nextSong()
        advanceUntilIdle()
        assertEquals("B2", fixture.controller.state.value.selectedSong?.title)
        fixture.coordinator.previousSong()
        advanceUntilIdle()
        assertEquals("A2", fixture.controller.state.value.selectedSong?.title)
    }
}
