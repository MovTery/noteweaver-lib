// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.Control
import javax.sound.sampled.DataLine
import javax.sound.sampled.Line
import javax.sound.sampled.LineListener
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine

class JavaSoundAudioSinkTest {

    @Test
    fun `blocking writes encode pcm and track consumed frames`() {
        val line = FakeSourceDataLine().apply { maxWriteBytes = 4 }
        val sink = createSink(line)
        val pcm = shortArrayOf(0x1234, -2, 32767, -32768)

        assertEquals(2, sink.writeBlocking(pcm, frameCount = 2))
        assertArrayEquals(
            byteArrayOf(
                0x34, 0x12, 0xFE.toByte(), 0xFF.toByte(),
                0xFF.toByte(), 0x7F, 0x00, 0x80.toByte()
            ),
            line.writtenBytes()
        )
        assertEquals(2, line.writeCalls)
        assertEquals(2, sink.consumedFrames)
        assertEquals(64, sink.capacityFrames)
    }

    @Test
    fun `pause preserves stream and flush establishes new frame origin`() {
        val line = FakeSourceDataLine()
        val sink = createSink(line)
        sink.writeBlocking(ShortArray(8), frameCount = 4)
        sink.ensureStarted()
        sink.pause()

        assertFalse(sink.started)
        assertEquals(1, line.stopCalls)
        assertEquals(4, sink.consumedFrames)

        sink.flush()
        assertEquals(1, line.flushCalls)
        assertEquals(0, sink.consumedFrames)
        assertEquals(0, line.devicePosition)
    }

    @Test
    fun `release is terminal and all later calls are safe no ops`() {
        val line = FakeSourceDataLine()
        val sink = createSink(line)
        sink.ensureStarted()
        sink.release()

        assertFalse(sink.started)
        assertEquals(1, line.closeCalls)
        assertEquals(2, sink.writeBlocking(ShortArray(4), frameCount = 2))
        assertEquals(0, line.writeCalls)
        sink.ensureStarted()
        assertEquals(1, line.startCalls)
        sink.pause()
        sink.flush()
        sink.release()
        assertEquals(1, line.closeCalls)
        assertEquals(0, sink.consumedFrames)
    }

    @Test
    fun `start stop and write failures are logged without false state`() {
        val line = FakeSourceDataLine()
        val logger = RecordingLogger()
        val sink = createSink(line, logger)
        line.failStart = true
        sink.ensureStarted()
        assertFalse(sink.started)

        line.failStart = false
        sink.ensureStarted()
        assertTrue(sink.started)
        line.failStop = true
        sink.pause()
        assertTrue(sink.started)
        line.failStop = false
        sink.pause()
        assertFalse(sink.started)

        line.failWrite = true
        assertEquals(0, sink.writeBlocking(ShortArray(4), frameCount = 2))
        assertTrue(logger.warnings.isNotEmpty())
    }

    @Test
    fun `unexpected device position reset keeps consumed frames monotonic`() {
        val line = FakeSourceDataLine().apply { consumeOnWrite = false }
        val sink = createSink(line)
        line.devicePosition = 100
        assertEquals(100, sink.consumedFrames)

        line.devicePosition = 20
        assertEquals(120, sink.consumedFrames)
    }

    @Test
    fun `open failure is surfaced and line is closed`() {
        val line = FakeSourceDataLine().apply { failOpen = true }

        assertThrows(LineUnavailableException::class.java) { createSink(line) }
        assertEquals(1, line.closeCalls)
    }

    private fun createSink(
        line: FakeSourceDataLine,
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
    ) = JavaSoundAudioSink(
        line = line,
        outputFormat = JavaSoundAudioSink.DEFAULT_OUTPUT_FORMAT,
        bufferFrames = 64,
        logger = logger
    )

    private class RecordingLogger : NoteWeaverLogger {
        val warnings = mutableListOf<String>()
        override fun info(tag: String, message: String) = Unit
        override fun warning(tag: String, message: String) {
            warnings += message
        }
    }

    private class FakeSourceDataLine : SourceDataLine {
        private var format: AudioFormat? = null
        private var bufferSize = 0
        private var opened = false
        private var running = false
        private val written = ByteArrayOutputStream()

        var devicePosition = 0L
        var consumeOnWrite = true
        var maxWriteBytes = Int.MAX_VALUE
        var failOpen = false
        var failStart = false
        var failStop = false
        var failWrite = false
        var writeCalls = 0
            private set
        var startCalls = 0
            private set
        var stopCalls = 0
            private set
        var flushCalls = 0
            private set
        var closeCalls = 0
            private set

        fun writtenBytes(): ByteArray = written.toByteArray()

        override fun open(format: AudioFormat, bufferSize: Int) {
            if (failOpen) throw LineUnavailableException("fake open failure")
            this.format = format
            this.bufferSize = bufferSize
            opened = true
        }

        override fun open(format: AudioFormat) = open(format, 1024)

        override fun open() = open(format ?: JavaSoundAudioSink.DEFAULT_OUTPUT_FORMAT, 1024)

        override fun close() {
            closeCalls++
            opened = false
            running = false
        }

        override fun isOpen(): Boolean = opened

        override fun write(buffer: ByteArray, offset: Int, length: Int): Int {
            writeCalls++
            if (failWrite) throw IllegalStateException("fake write failure")
            check(opened) { "line is not open" }
            val count = minOf(length, maxWriteBytes)
            if (count > 0) {
                written.write(buffer, offset, count)
                if (consumeOnWrite) devicePosition += count / 4
            }
            return count
        }

        override fun start() {
            startCalls++
            if (failStart) throw IllegalStateException("fake start failure")
            running = true
        }

        override fun stop() {
            stopCalls++
            if (failStop) throw IllegalStateException("fake stop failure")
            running = false
        }

        override fun flush() {
            flushCalls++
            devicePosition = 0L
        }

        override fun drain() = Unit

        override fun isRunning(): Boolean = running

        override fun isActive(): Boolean = running

        override fun getFormat(): AudioFormat = format ?: JavaSoundAudioSink.DEFAULT_OUTPUT_FORMAT

        override fun getBufferSize(): Int = bufferSize

        override fun available(): Int = 0

        override fun getFramePosition(): Int = devicePosition.toInt()

        override fun getLongFramePosition(): Long = devicePosition

        override fun getMicrosecondPosition(): Long = devicePosition * 1_000_000 / 48_000

        override fun getLevel(): Float = -1f

        override fun getLineInfo(): Line.Info =
            DataLine.Info(SourceDataLine::class.java, getFormat(), bufferSize)

        override fun getControls(): Array<Control> = emptyArray()

        override fun isControlSupported(type: Control.Type): Boolean = false

        override fun getControl(type: Control.Type): Control =
            throw IllegalArgumentException("no controls")

        override fun addLineListener(listener: LineListener) = Unit

        override fun removeLineListener(listener: LineListener) = Unit
    }
}
