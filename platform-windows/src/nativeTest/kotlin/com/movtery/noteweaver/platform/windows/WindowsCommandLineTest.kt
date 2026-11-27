// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull

class WindowsCommandLineTest {
    @Test
    fun `unicode quoted command line preserves arguments`() {
        val args = decodeWindowsCommandLine(
            "\"C:\\Program Files\\音符\\播放器.exe\" " +
                "--song \"D:\\NBS Songs\\バケモノの唄.nbs\" --volume 0.1"
        )

        assertNotNull(args)
        assertContentEquals(
            arrayOf("--song", "D:\\NBS Songs\\バケモノの唄.nbs", "--volume", "0.1"),
            args
        )
    }
}
