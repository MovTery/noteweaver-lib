// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows

import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.get
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.cinterop.wcstr
import platform.windows.CommandLineToArgvW
import platform.windows.GetCommandLineW
import platform.windows.LocalFree

/** 使用 UTF-16 Windows 命令行，避免 MinGW 窄字符 argv 丢失非系统代码页字符。 */
@OptIn(ExperimentalForeignApi::class)
internal fun windowsCommandLineArgs(fallback: Array<String>): Array<String> {
    val commandLine = GetCommandLineW()?.toKString() ?: return fallback
    return decodeWindowsCommandLine(commandLine) ?: fallback
}

@OptIn(ExperimentalForeignApi::class)
internal fun decodeWindowsCommandLine(commandLine: String): Array<String>? = memScoped {
    val count = alloc<IntVar>()
    val argv = CommandLineToArgvW(commandLine.wcstr.ptr, count.ptr) ?: return@memScoped null
    try {
        // CommandLineToArgvW 返回 LPWSTR*；逐项读取其中的宽字符串指针
        val wideArgv = argv.reinterpret<CPointerVar<UShortVar>>()
        val args = mutableListOf<String>()
        for (index in 1 until count.value) {
            args += wideArgv[index]?.toKString() ?: return@memScoped null
        }
        args.toTypedArray()
    } finally {
        LocalFree(argv.reinterpret())
    }
}
