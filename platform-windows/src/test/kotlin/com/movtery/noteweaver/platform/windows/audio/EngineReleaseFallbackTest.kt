// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.audio.DecodedSample
import com.movtery.noteweaver.audio.InstrumentSampleBank
import com.movtery.noteweaver.audio.NbsPlayerEngine
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsLayer
import com.movtery.noteweaver.format.NbsNote
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.sound.InstrumentSound
import com.movtery.noteweaver.sound.SoundResolution
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import org.junit.Test
import java.util.concurrent.locks.LockSupport
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.Control
import javax.sound.sampled.DataLine
import javax.sound.sampled.Line
import javax.sound.sampled.LineListener
import javax.sound.sampled.SourceDataLine

/** release 的兜底路径：阻塞写不响应中断时，调用线程直接释放设备解除阻塞 */
class EngineReleaseFallbackTest {

    /** write 陷入死循环，忽略中断，只有 close 能解除 */
    private class BlockingSourceDataLine : SourceDataLine {
        @Volatile
        var closed = false
            private set

        @Volatile
        var blockedInWrite = false
            private set
        var writeCalls = 0
            private set
        var closeCalls = 0
            private set
        private var opened = false

        override fun write(buffer: ByteArray, offset: Int, length: Int): Int {
            writeCalls++
            blockedInWrite = true
            while (!closed) {
                // parkNanos 在中断时返回但循环继续，模拟“忽略中断”的死写
                LockSupport.parkNanos(20_000_000L)
            }
            blockedInWrite = false
            return length
        }

        override fun close() {
            closeCalls++
            closed = true
            opened = false
        }

        override fun open(format: AudioFormat, bufferSize: Int) {
            opened = true
        }

        override fun open(format: AudioFormat) = open(format, 1024)
        override fun open() = open(JavaSoundAudioSink.DEFAULT_OUTPUT_FORMAT, 1024)
        override fun isOpen(): Boolean = opened
        override fun start() = Unit
        override fun stop() = Unit
        override fun flush() = Unit
        override fun drain() = Unit
        override fun isRunning(): Boolean = false
        override fun isActive(): Boolean = false
        override fun getFormat(): AudioFormat = JavaSoundAudioSink.DEFAULT_OUTPUT_FORMAT
        override fun getBufferSize(): Int = 1024
        override fun available(): Int = 0
        override fun getFramePosition(): Int = 0
        override fun getLongFramePosition(): Long = 0L
        override fun getMicrosecondPosition(): Long = 0L
        override fun getLevel(): Float = -1f
        override fun getLineInfo(): Line.Info =
            DataLine.Info(SourceDataLine::class.java, getFormat())
        override fun getControls(): Array<Control> = emptyArray()
        override fun isControlSupported(type: Control.Type): Boolean = false
        override fun getControl(type: Control.Type): Control =
            throw IllegalArgumentException("no controls")
        override fun addLineListener(listener: LineListener) = Unit
        override fun removeLineListener(listener: LineListener) = Unit
    }

    private fun song() = NbsSong(
        version = 5,
        lengthTicks = 400,
        layerCount = 1,
        title = "fallback",
        author = null,
        originalAuthor = null,
        description = null,
        tempo = 10f,
        loop = false,
        maxLoopCount = 0,
        loopStartTick = 0,
        layers = mapOf(
            0 to NbsLayer(0, "", 100, 100,
                (0 until 400).associateWith { NbsNote(0, 45, 100, 100, 0) })
        ),
        customInstruments = emptyList()
    )

    @Test
    fun `engine release unblocks a sink stuck in blocking write`() = runBlocking {
        val line = BlockingSourceDataLine()
        val sink = JavaSoundAudioSink(
            line = line,
            outputFormat = JavaSoundAudioSink.DEFAULT_OUTPUT_FORMAT,
            bufferFrames = 64,
            logger = NoteWeaverLogger.NOOP
        )
        val engine = NbsPlayerEngine(
            bank = InstrumentSampleBank(
                decoder = { DecodedSample(FloatArray(480) { 0.5f }, 48_000) }
            ),
            sink = sink
        )
        val sounds = SoundResolution(listOf(InstrumentSound(0, "fake".toPath())), emptySet())
        launch(Dispatchers.Default) { engine.load(song(), sounds, autoPlay = true) }.join()

        // 等混音线程卡进阻塞写
        withTimeout(10_000) { while (!line.blockedInWrite) delay(10) }

        val start = System.currentTimeMillis()
        engine.release()
        val elapsed = System.currentTimeMillis() - start

        assertTrue("line was not closed by fallback", line.closed)
        assertFalse("sink must not stay started after release", sink.started)
        assertTrue("release took too long: ${elapsed}ms", elapsed < 6000)
    }
}
