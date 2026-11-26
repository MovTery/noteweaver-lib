// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.diagnostics

/** 接入端日志出口 */
interface NoteWeaverLogger {
    fun info(tag: String, message: String)
    fun warning(tag: String, message: String)

    companion object {
        val NOOP: NoteWeaverLogger = object : NoteWeaverLogger {
            override fun info(tag: String, message: String) = Unit
            override fun warning(tag: String, message: String) = Unit
        }
    }
}
