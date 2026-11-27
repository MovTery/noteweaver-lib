// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft

import com.movtery.noteweaver.io.WindowsFileSystem
import okio.FileSystem
import okio.Path

internal actual val providerFileSystem: FileSystem = WindowsFileSystem

internal actual fun Path.canonicalPath(): Path = WindowsFileSystem.fullPath(this)
