// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalForeignApi::class)

package com.movtery.noteweaver.provider.minecraft

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.windows.GetFullPathNameA
import platform.windows.MAX_PATH

internal actual val providerFileSystem: FileSystem = FileSystem.SYSTEM

internal actual val providerIODispatcher: CoroutineDispatcher = Dispatchers.Default

/**
 * Win32 `GetFullPathName` 展开 `.`/`..` 段与相对路径；超出 MAX_PATH 时保持原路径
 */
internal actual fun Path.canonicalPath(): Path {
    val input = toString()
    val buffer = ByteArray(MAX_PATH)
    return buffer.usePinned { pinned ->
        val length = GetFullPathNameA(
            lpFileName = input,
            nBufferLength = buffer.size.toUInt(),
            lpBuffer = pinned.addressOf(0),
            lpFilePart = null
        )
        if (length > 0u && length < buffer.size.toUInt()) {
            pinned.addressOf(0).toKString().toPath()
        } else {
            this
        }
    }
}
