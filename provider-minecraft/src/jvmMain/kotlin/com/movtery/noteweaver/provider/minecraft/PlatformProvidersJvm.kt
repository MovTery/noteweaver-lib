// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import java.io.File

internal actual val providerFileSystem: FileSystem = FileSystem.SYSTEM

internal actual val providerIODispatcher: CoroutineDispatcher = Dispatchers.IO

internal actual fun Path.canonicalPath(): Path =
    File(toString()).canonicalFile.absolutePath.toPath()
