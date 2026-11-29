// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.controller

import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNotSame
import junit.framework.TestCase.assertSame
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class NbsDirectoryLibraryScannerTest {

    @Test
    fun `recursive scan sorts valid songs and skips invalid or unrelated files`() = runTest {
        val directory = Files.createTempDirectory("noteweaver-library").toFile()
        try {
            val nested = File(directory, "nested").apply { mkdirs() }
            File(directory, "B.NBS").writeBytes(nbsBytes("B"))
            File(directory, "a.nbs").writeBytes(nbsBytes("A"))
            File(nested, "c.nbs").writeBytes(nbsBytes("C"))
            File(directory, "broken.nbs").writeBytes(byteArrayOf(0, 1, 2))
            File(directory, "notes.txt").writeText("not an NBS file")

            val entries = NbsDirectoryLibraryScanner(directory.absolutePath.toPath()).scan()

            assertEquals(listOf("A", "B", "C"), entries.map { it.song.title })
            // Path 与 File 都由临时目录字符串构造，父目录断言按路径文本比较
            assertTrue(
                entries.single { it.song.title == "C" }.file.parent!!.toString() ==
                    nested.absolutePath
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `unchanged files reuse cached parse results across scans`() = runTest {
        val directory = Files.createTempDirectory("noteweaver-library").toFile()
        try {
            val file = File(directory, "A.nbs")
            file.writeBytes(nbsBytes("A"))
            // 刚写完的文件在 Windows 上首次读取的 mtime 可能尚未落定，显式固定以避免时序抖动
            file.setLastModified(System.currentTimeMillis() - 60_000)

            val scanner = NbsDirectoryLibraryScanner(directory.absolutePath.toPath())
            val first = scanner.scan()
            val second = scanner.scan()

            assertSame(first.single().song, second.single().song)

            file.writeBytes(nbsBytes("B"))
            file.setLastModified(file.lastModified() + 2_000)
            val third = scanner.scan()

            assertNotSame(first.single().song, third.single().song)
            assertEquals(listOf("B"), third.map { it.song.title })
        } finally {
            directory.deleteRecursively()
        }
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
