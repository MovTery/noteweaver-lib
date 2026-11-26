// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.movtery.noteweaver.controller

import com.movtery.noteweaver.audio.NbsPlayState
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

class NbsPlayerControllerTest {

    @Test
    fun `refresh publishes scanned library`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )

        advanceUntilIdle()

        val state = fixture.controller.state.value
        assertEquals("state=$state", entries, state.library)
        assertFalse(fixture.controller.state.value.isRefreshing)
        assertNull(fixture.controller.state.value.error)
    }

    @Test
    fun `new selection cancels old load and suppresses stale callback`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        val gate = fixture.player.gateLoad("A")
        var resultA: Boolean? = null
        var resultB: Boolean? = null

        fixture.controller.selectSong(entries[0]) { resultA = it }
        advanceUntilIdle()
        gate.started.await()
        fixture.controller.selectSong(entries[1]) { resultB = it }
        advanceUntilIdle()

        assertNull(resultA)
        assertEquals("state=${fixture.controller.state.value}, attempts=${fixture.player.loadAttempts}", true, resultB)
        assertEquals(listOf("A", "B"), fixture.player.loadAttempts)
        assertEquals(listOf(false), fixture.player.autoPlayValues)
        assertEquals("B", fixture.controller.state.value.selectedSong?.title)
        assertEquals(NbsPlayState.STOPPED, fixture.controller.playback.value.playState)
        assertEquals(0, fixture.player.playCount)
    }

    @Test
    fun `dispose cancels pending load without releasing player`() = runTest {
        val entry = testEntry("A")
        val fixture = ControllerFixture(
            this, listOf(entry), UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        val gate = fixture.player.gateLoad("A")
        var completed = false

        fixture.controller.selectSong(entry) { completed = true }
        advanceUntilIdle()
        gate.started.await()
        fixture.controller.dispose()
        advanceUntilIdle()

        assertFalse(completed)
        assertNull(fixture.controller.state.value.loadingFile)
        assertFalse(fixture.player.released)
    }
}
