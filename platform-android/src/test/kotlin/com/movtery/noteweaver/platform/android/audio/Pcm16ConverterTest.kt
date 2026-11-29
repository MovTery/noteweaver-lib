// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Pcm16ConverterTest {

    @Test
    fun `stereo pcm16 is averaged and normalized`() {
        val pcm = pcm16ChunksToMonoNormalized(
            chunks = listOf(shortArrayOf(32767, 32767, -32768, 0, 16384, -16384)),
            channels = 2
        )

        assertArrayEquals(
            floatArrayOf(32767f / 32768f, -0.5f, 0f),
            pcm,
            0.000001f
        )
    }

    @Test
    fun `multi channel conversion uses every channel in the frame`() {
        val pcm = pcm16ChunksToMonoNormalized(
            chunks = listOf(shortArrayOf(3000, 6000, 9000, -3000, -6000, -9000)),
            channels = 3
        )

        assertArrayEquals(
            floatArrayOf(6000f / 32768f, -6000f / 32768f),
            pcm,
            0.000001f
        )
    }

    @Test
    fun `chunks are concatenated and incomplete trailing frame is ignored`() {
        val pcm = pcm16ChunksToMonoNormalized(
            chunks = listOf(shortArrayOf(1000, 3000), shortArrayOf(2000, 4000, 1)),
            channels = 2
        )

        assertEquals(2, pcm.size)
        assertArrayEquals(
            floatArrayOf(2000f / 32768f, 3000f / 32768f),
            pcm,
            0.000001f
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `invalid channel count is rejected`() {
        pcm16ChunksToMonoNormalized(emptyList(), channels = 0)
    }
}
