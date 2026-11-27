// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.io

import okio.FileSystem

/**
 * 平台默认文件系统。okio 的 `FileSystem.SYSTEM` 是平台专属声明而非 common API，
 * 这里以 expect/actual 暴露给 common 代码，保持与平台直接访问相同的语义。
 */
internal expect val systemFileSystem: FileSystem
