// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft

import kotlinx.coroutines.CoroutineDispatcher
import okio.FileSystem
import okio.Path

internal expect val providerFileSystem: FileSystem

internal expect val providerIODispatcher: CoroutineDispatcher

internal expect fun Path.canonicalPath(): Path
