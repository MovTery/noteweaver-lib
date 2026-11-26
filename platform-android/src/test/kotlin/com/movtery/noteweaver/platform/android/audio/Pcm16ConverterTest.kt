// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Pcm16ConverterTest {

    @Test
    fun `stereo pcm16 is averaged and normalized`() {
        val pcm = pcm16ToMonoNormalized(
            bytes = shortsToBytes(shortArrayOf(32767, 32767, -32768, 0, 16384, -16384)),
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
        val pcm = pcm16ToMonoNormalized(
            bytes = shortsToBytes(shortArrayOf(3000, 6000, 9000, -3000, -6000, -9000)),
            channels = 3
        )

        assertArrayEquals(
            floatArrayOf(6000f / 32768f, -6000f / 32768f),
            pcm,
            0.000001f
        )
    }

    @Test
    fun `incomplete trailing frame and byte are ignored`() {
        val completeFrame = shortsToBytes(shortArrayOf(1000, 3000))
        val input = completeFrame + byteArrayOf(1, 2, 3)

        val pcm = pcm16ToMonoNormalized(input, channels = 2)

        assertEquals(1, pcm.size)
        assertArrayEquals(floatArrayOf(2000f / 32768f), pcm, 0.000001f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `invalid channel count is rejected`() {
        pcm16ToMonoNormalized(ByteArray(0), channels = 0)
    }

    private fun shortsToBytes(shorts: ShortArray): ByteArray {
        val bytes = ByteArray(shorts.size * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shorts)
        return bytes
    }
}
