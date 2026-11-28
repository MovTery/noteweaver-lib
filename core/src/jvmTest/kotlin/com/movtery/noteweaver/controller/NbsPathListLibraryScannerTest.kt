// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.controller

import junit.framework.TestCase.assertEquals
import kotlinx.coroutines.test.runTest
import okio.Path
import okio.Path.Companion.toPath
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class NbsPathListLibraryScannerTest {

    @Test
    fun `path list keeps given order and skips missing or invalid files`() = runTest {
        val directory = Files.createTempDirectory("noteweaver-path-list").toFile()
        try {
            val first = File(directory, "first.nbs").apply { writeBytes(nbsBytes("First")) }
            val second = File(directory, "second.nbs").apply { writeBytes(nbsBytes("Second")) }
            val missing = File(directory, "missing.nbs")
            val broken = File(directory, "broken.nbs").apply { writeBytes(byteArrayOf(9, 9, 9)) }

            val entries = NbsPathListLibraryScanner(
                listOf(second.absolutePath.toPath(), missing.absolutePath.toPath(),
                    first.absolutePath.toPath(), broken.absolutePath.toPath())
            ).scan()

            // 顺序与宿主给定顺序一致；缺失与损坏条目被跳过
            assertEquals(listOf("Second", "First"), entries.map { it.song.title })
            assertEquals(second.absolutePath, entries[0].file.toString())
            assertEquals(first.absolutePath, entries[1].file.toString())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `empty path list yields empty library`() = runTest {
        assertEquals(emptyList<NbsLibraryEntry>(), NbsPathListLibraryScanner(emptyList<Path>()).scan())
    }

    private fun nbsBytes(title: String): ByteArray {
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

    private class NbsBytes {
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
}
