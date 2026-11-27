// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class VorbisSampleDecoderTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `self contained ogg decodes to mono pcm at source rate`() = runTest {
        val warnings = mutableListOf<String>()
        val logger = object : NoteWeaverLogger {
            override fun info(tag: String, message: String) = Unit
            override fun warning(tag: String, message: String) {
                warnings += message
            }
        }
        val decoded = VorbisSampleDecoder(logger = logger).decode(copyTestTone().absolutePath.toPath())

        assertNotNull(warnings.joinToString(), decoded)
        decoded!!
        assertTrue(decoded.sampleRate == 22_050)
        assertTrue("unexpected frame count: ${decoded.pcm.size}", decoded.pcm.size in 800..1_400)
        assertTrue(decoded.pcm.any { abs(it) > 0.1f })
        assertTrue(decoded.pcm.all { it.isFinite() && abs(it) <= 1f })
    }

    @Test
    fun `decoded tone preserves a continuous waveform`() = runTest {
        val decoded = VorbisSampleDecoder().decode(copyTestTone().absolutePath.toPath())

        assertNotNull(decoded)
        decoded!!
        val maxDelta = decoded.pcm.asSequence()
            .zipWithNext()
            .maxOf { (first, second) -> abs(second - first) }
        assertTrue(
            "PCM byte order corrupted the decoded waveform; max delta=$maxDelta",
            maxDelta < 0.2f
        )
    }

    @Test
    fun `missing or malformed audio returns null`() = runTest {
        val decoder = VorbisSampleDecoder()
        val malformed = temporaryFolder.newFile("malformed.ogg").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        assertNull(decoder.decode(File(temporaryFolder.root, "missing.ogg").absolutePath.toPath()))
        assertNull(decoder.decode(malformed.absolutePath.toPath()))
    }

    private fun copyTestTone(): File {
        val target = temporaryFolder.newFile("tone.ogg")
        val path = "com/movtery/noteweaver/platform/windows/audio/tone-stereo-22050.ogg"
        val input = requireNotNull(javaClass.classLoader.getResourceAsStream(path)) {
            "missing test resource: $path"
        }
        input.use { source ->
            target.outputStream().use { output -> source.copyTo(output) }
        }
        return target
    }
}
