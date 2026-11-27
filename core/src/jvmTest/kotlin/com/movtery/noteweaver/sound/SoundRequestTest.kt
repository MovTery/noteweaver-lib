// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.sound

import com.movtery.noteweaver.format.NbsCustomInstrument
import com.movtery.noteweaver.format.NbsInstrument
import com.movtery.noteweaver.format.NbsLayer
import com.movtery.noteweaver.format.NbsNote
import com.movtery.noteweaver.format.NbsSong
import org.junit.Assert.assertEquals
import org.junit.Test

class SoundRequestTest {
    @Test
    fun `request contains only instruments used by the song`() {
        val song = NbsSong(
            version = 5,
            lengthTicks = 2,
            layerCount = 1,
            title = "request",
            tempo = 10f,
            loop = false,
            maxLoopCount = 0,
            loopStartTick = 0,
            layers = mapOf(
                0 to NbsLayer(
                    index = 0,
                    name = "main",
                    volume = 100,
                    panning = 100,
                    notes = mapOf(
                        0 to NbsNote(0, 45, 100, 100, 0),
                        1 to NbsNote(NbsInstrument.VANILLA_COUNT + 1, 45, 100, 100, 0)
                    )
                )
            ),
            customInstruments = listOf(
                NbsCustomInstrument(0, "unused", "unused.ogg", 45, 1),
                NbsCustomInstrument(1, "used", "used.ogg", 45, 1)
            )
        )

        val request = SoundRequest.from(song)

        assertEquals(setOf(NbsInstrument.HARP), request.instruments)
        assertEquals(listOf(1), request.customInstruments.map { it.index })
    }
}
