// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class Pcm16ConverterTest {

    @Test
    fun `stereo big endian pcm16 is averaged and normalized`() {
        val pcm = pcm16BigEndianToMonoNormalized(
            bytes = byteArrayOf(
                0x7F, 0xFF.toByte(), 0x7F, 0xFF.toByte(),
                0x80.toByte(), 0x00, 0x00, 0x00,
                0x40, 0x00, 0xC0.toByte(), 0x00
            ),
            channels = 2
        )

        assertArrayEquals(
            floatArrayOf(32767f / 32768f, -0.5f, 0f),
            pcm,
            0.000001f
        )
    }

    @Test
    fun `incomplete trailing frame and byte are ignored`() {
        val pcm = pcm16BigEndianToMonoNormalized(
            bytes = byteArrayOf(0x03, 0xE8.toByte(), 0x0B, 0xB8.toByte(), 1, 2, 3),
            channels = 2
        )

        assertEquals(1, pcm.size)
        assertArrayEquals(floatArrayOf(2000f / 32768f), pcm, 0.000001f)
    }

    @Test
    fun `short samples are encoded as little endian bytes`() {
        val output = ByteArray(8)
        encodePcm16LittleEndian(
            pcm = shortArrayOf(0x1234, -2, 32767, -32768),
            offsetInSamples = 0,
            sampleCount = 4,
            output = output
        )

        assertArrayEquals(
            byteArrayOf(
                0x34, 0x12, 0xFE.toByte(), 0xFF.toByte(),
                0xFF.toByte(), 0x7F, 0x00, 0x80.toByte()
            ),
            output
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `invalid channel count is rejected`() {
        pcm16BigEndianToMonoNormalized(ByteArray(0), channels = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `too small encoding output is rejected`() {
        encodePcm16LittleEndian(ShortArray(2), offsetInSamples = 0, sampleCount = 2, output = ByteArray(3))
    }
}
