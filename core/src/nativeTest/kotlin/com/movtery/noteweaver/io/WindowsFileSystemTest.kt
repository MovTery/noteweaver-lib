// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.io

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.wcstr
import okio.Path
import okio.Path.Companion.toPath
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.GetCurrentProcessId
import platform.windows.GetFileAttributesW
import platform.windows.INVALID_FILE_ATTRIBUTES
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class WindowsFileSystemTest {
    @Test
    fun `unicode paths operate on real windows file names`() {
        val root = "noteweaver-wide-io-${GetCurrentProcessId()}".toPath()
        val directory = root / "谱面-バケモノ"
        val file = directory / "バケモノの唄-音符.nbs"
        val bytes = byteArrayOf(0, 1, 2, 127, -128, -1)
        WindowsFileSystem.deleteRecursively(root, mustExist = false)
        try {
            WindowsFileSystem.createDirectories(directory)
            WindowsFileSystem.write(file) { write(bytes) }

            val attributes = win32Attributes(file)
            assertTrue(attributes != INVALID_FILE_ATTRIBUTES)
            assertTrue(attributes and FILE_ATTRIBUTE_DIRECTORY.toUInt() == 0u)
            assertContentEquals(bytes, WindowsFileSystem.read(file) { readByteArray() })

            val metadata = WindowsFileSystem.metadataOrNull(file)
            assertNotNull(metadata)
            assertTrue(metadata.isRegularFile)
            assertEquals(bytes.size.toLong(), metadata.size)
            assertNotNull(metadata.lastModifiedAtMillis)
            assertEquals(listOf(file), WindowsFileSystem.list(directory))
            assertTrue(file in WindowsFileSystem.listRecursively(root))

            val absolute = WindowsFileSystem.canonicalize(file)
            assertTrue(absolute.isAbsolute)
            assertTrue(win32Attributes(absolute) != INVALID_FILE_ATTRIBUTES)
            assertContentEquals(bytes, WindowsFileSystem.read(absolute) { readByteArray() })
        } finally {
            WindowsFileSystem.deleteRecursively(root, mustExist = false)
        }
    }

    private fun win32Attributes(path: Path): UInt = memScoped {
        GetFileAttributesW(path.toString().wcstr.ptr)
    }
}
