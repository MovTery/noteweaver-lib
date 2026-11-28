// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.movtery.noteweaver.controller

import com.movtery.noteweaver.audio.NbsPlayState
import junit.framework.TestCase.assertEquals
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.Path
import okio.Path.Companion.toPath
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NbsPathListControllerTest {

    @Test
    fun `refreshLibraryWith replaces the library and the coordinator follows it`() = runTest {
        val entries = listOf(testEntry("A"), testEntry("B"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()
        assertEquals(listOf("A", "B"), fixture.controller.state.value.library.map { it.song.title })

        // 路径列表来源走真实文件解析，需要真实有效的 NBS 文件
        val directory = Files.createTempDirectory("noteweaver-path-list-ctl").toFile()
        try {
            val soloFile = File(directory, "solo.nbs").apply { writeBytes(nbsTestBytes("Solo")) }
            fixture.controller.refreshLibraryWith(listOf(soloFile.absolutePath.toPath()))
            advanceUntilIdle()
            val soloEntry = fixture.controller.state.value.library.single()
            assertEquals("Solo", soloEntry.song.title)

            // 协调器只消费当前库：独奏列表内播放与自然结束语义不受影响
            fixture.coordinator.selectSong(soloEntry)
            advanceUntilIdle()
            assertEquals("Solo", fixture.controller.state.value.selectedSong?.title)
            assertEquals(NbsPlayState.PLAYING, fixture.controller.playback.value.playState)

            fixture.player.finishNaturally()
            advanceUntilIdle()
            // 库内仅一首，SEQUENTIAL 到列表末尾自然停止
            assertEquals("Solo", fixture.controller.state.value.selectedSong?.title)
            assertEquals(NbsPlayState.STOPPED, fixture.controller.playback.value.playState)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `refreshLibraryWith with empty list clears the library`() = runTest {
        val entries = listOf(testEntry("A"))
        val fixture = ControllerFixture(
            this, entries, UnconfinedTestDispatcher(testScheduler)
        )
        advanceUntilIdle()

        fixture.controller.refreshLibraryWith(emptyList())
        advanceUntilIdle()
        assertEquals(emptyList<NbsLibraryEntry>(), fixture.controller.state.value.library)
        assertEquals(null, fixture.controller.state.value.selectedSong)
    }
}
