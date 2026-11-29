// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WaveOutDeviceProviderTest {
    @Test
    fun `default endpoint maps to a wave out device when one is available`() {
        val provider = WindowsWaveOutDeviceProvider
        val defaultId = provider.defaultDeviceId() ?: return
        assertNotNull(provider.resolve(defaultId), "Default endpoint has no waveOut mapping")
        val devices = provider.enumerate()

        assertTrue(devices.any { it.id.equals(defaultId, ignoreCase = true) })
        assertTrue(devices.none { it.id.isBlank() || it.name.isBlank() })
    }
}
