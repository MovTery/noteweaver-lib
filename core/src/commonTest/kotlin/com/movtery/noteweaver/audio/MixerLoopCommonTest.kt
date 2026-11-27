// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsLayer
import com.movtery.noteweaver.format.NbsNote
import com.movtery.noteweaver.format.NbsSong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MixerLoopCommonTest {

    @Test
    fun `mixer loop reaches natural end and exits on release`() {
        val sink = RecordingSink()
        val loop = MixerLoop(
            sink = sink,
            queue = MixerCommandQueue(),
            onState = {},
            configureAudioThread = {},
            logger = NoteWeaverLogger.NOOP
        )
        val host = createMixerHost(loop)
        host.start()
        loop.submit(LoadCommand(buildTimeline(testSong()), emptyMap(), autoPlay = true))

        // join 兼作跨平台短延时：循环活着时阻塞 100ms 后返回 false
        while (loop.core.mixState != MixState.FINISHED && host.isAlive) {
            host.join(100)
        }
        assertEquals(MixState.FINISHED, loop.core.mixState)

        loop.submit(ReleaseCommand)
        assertTrue(host.join(5_000), message = "mixer host did not exit on release")
        assertTrue(sink.writtenFrames > 0L, message = "expected at least one natural end event")
    }

    /** 极短谱面：2 tick、5 tps，无有效曲内循环，自然结束后进入 FINISHED。 */
    private fun testSong(): NbsSong = NbsSong(
        version = 5,
        lengthTicks = 2,
        layerCount = 1,
        title = "smoke",
        author = null,
        originalAuthor = null,
        description = null,
        importedFrom = null,
        tempo = 5f,
        loop = false,
        maxLoopCount = 0,
        loopStartTick = 0,
        layers = mapOf(
            0 to NbsLayer(
                index = 0,
                name = "layer",
                volume = 100,
                panning = 100,
                notes = mapOf(0 to NbsNote(0, 45, 100, 100, 0))
            )
        ),
        customInstruments = emptyList()
    )

    private class RecordingSink : NbsAudioSink {
        var writtenFrames = 0L
            private set

        override var capacityFrames: Long = SongTimeline.BLOCK_FRAMES * 8L
            private set

        override var started: Boolean = false
            private set

        override val consumedFrames: Long
            get() = writtenFrames

        override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
            writtenFrames += frameCount
            return frameCount
        }

        override fun ensureStarted() {
            started = true
        }

        override fun pause() {
            started = false
        }

        override fun flush() = Unit

        override fun release() {
            started = false
        }
    }
}
