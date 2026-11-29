// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.platform.windows.audio.bridge.nw_waveout_default_endpoint_id
import com.movtery.noteweaver.platform.windows.audio.bridge.nw_waveout_device_count
import com.movtery.noteweaver.platform.windows.audio.bridge.nw_waveout_device_name
import com.movtery.noteweaver.platform.windows.audio.bridge.nw_waveout_query_endpoint_id
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString

/** A stable Windows endpoint ID and its user-facing output name. */
data class WindowsOutputDevice(
    val id: String,
    val name: String
)

/** Device operations are kept separate from playback so hot-switch behavior is testable without hardware. */
internal interface WaveOutDeviceProvider {
    fun enumerate(): List<WindowsOutputDevice>

    /** Resolves a stable endpoint ID to the current waveOut numeric ID, or null when unavailable. */
    fun resolve(deviceId: String): UInt?

    /** Current default render endpoint ID, or null when Windows cannot provide one. */
    fun defaultDeviceId(): String?
}

@OptIn(ExperimentalForeignApi::class)
internal object WindowsWaveOutDeviceProvider : WaveOutDeviceProvider {
    override fun enumerate(): List<WindowsOutputDevice> = buildList {
        val count = nw_waveout_device_count()
        for (id in 0u until count) {
            val endpointId = queryEndpointId(id) ?: continue
            val name = readWideString { output, capacity ->
                nw_waveout_device_name(id, output, capacity)
            } ?: endpointId
            add(WindowsOutputDevice(endpointId, name))
        }
    }

    override fun resolve(deviceId: String): UInt? {
        val count = nw_waveout_device_count()
        for (id in 0u until count) {
            if (queryEndpointId(id)?.equals(deviceId, ignoreCase = true) == true) return id
        }
        return null
    }

    override fun defaultDeviceId(): String? = readWideString { output, capacity ->
        nw_waveout_default_endpoint_id(output, capacity)
    }

    private fun queryEndpointId(deviceId: UInt): String? = readWideString { output, capacity ->
        nw_waveout_query_endpoint_id(deviceId, output, capacity)
    }

    private fun readWideString(
        query: (CPointer<UShortVar>?, UInt) -> UInt
    ): String? = memScoped {
        val required = query(null, 0u)
        if (required == 0u || required > 65536u) return@memScoped null
        val buffer = allocArray<UShortVar>(required.toInt())
        val result = query(buffer, required)
        if (result == 0u || result > required) null else buffer.toKString()
    }
}
