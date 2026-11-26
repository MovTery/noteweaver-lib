// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.audio

import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import org.junit.Test

/** 设备句柄 fake 驱动的 sink 语义测试：创建失败、写入异常、pause/flush 失败与容量回传 */
class AudioTrackSinkTest {

    private class FakeHandle : AudioTrackHandle {
        var playResult = true
        var pauseResult = true
        var flushResult = true
        var writeException: Exception? = null
        val writeResults = ArrayDeque<Int>()
        var head = 0
        var underrunCount = 0
        var released = false
            private set

        override fun play(): Boolean = playResult
        override fun pause(): Boolean = pauseResult
        override fun flush(): Boolean = flushResult
        override fun release() {
            released = true
        }

        override fun write(pcm: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
            writeResults.removeFirstOrNull()?.let { return it }
            writeException?.let {
                writeException = null
                throw it
            }
            return sizeInShorts
        }

        override val headPosition: Int
            get() = head
        override val underruns: Int
            get() = underrunCount
    }

    private class CountingFactory(private val handle: FakeHandle?) : AudioTrackFactory {
        var createCalls = 0
            private set

        override fun create(bufferBytes: Int): CreatedAudioTrack? {
            createCalls++
            return handle?.let { CreatedAudioTrack(it, capacityFrames = 19_200L) }
        }
    }

    private class RecordingLogger : NoteWeaverLogger {
        val warnings = mutableListOf<String>()

        override fun info(tag: String, message: String) = Unit

        override fun warning(tag: String, message: String) {
            warnings += message
        }
    }

    private val blockFrames = SongTimeline.BLOCK_FRAMES

    private fun sinkFor(
        handle: FakeHandle?,
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
    ): Pair<AudioTrackSink, CountingFactory> {
        val factory = CountingFactory(handle)
        return AudioTrackSink(bufferBlocks = 4, deviceFactory = factory, logger = logger) to factory
    }

    @Test
    fun `unavailable device reports zero progress instead of fake success`() {
        val (sink, factory) = sinkFor(null)
        val pcm = ShortArray(blockFrames * 2)

        assertEquals(0, sink.writeBlocking(pcm, blockFrames))
        assertFalse(sink.started)
        assertEquals(1, factory.createCalls) // 失败后下一块会再次尝试创建
    }

    @Test
    fun `write exception and no-progress return partial frames`() {
        val handle = FakeHandle()
        val (sink, _) = sinkFor(handle)
        val pcm = ShortArray(blockFrames * 2)
        val total = blockFrames * 2

        // 半途抛异常：只记已接受部分
        handle.writeResults.addLast(total / 2)
        handle.writeException = IllegalStateException("fake write failure")
        assertEquals(blockFrames / 2, sink.writeBlocking(pcm, blockFrames))

        // 零进展：直接返回 0
        handle.writeResults.addLast(0)
        assertEquals(0, sink.writeBlocking(pcm, blockFrames))
    }

    @Test
    fun `pause failure keeps started for retry and success clears it`() {
        val handle = FakeHandle()
        val (sink, _) = sinkFor(handle)
        sink.ensureStarted()
        assertTrue(sink.started)

        handle.pauseResult = false
        sink.pause()
        assertTrue("failed pause must not clear started", sink.started)

        handle.pauseResult = true
        sink.pause()
        assertFalse(sink.started)
    }

    @Test
    fun `flush failure keeps stream basis and success rebuilds it`() {
        val handle = FakeHandle()
        val (sink, _) = sinkFor(handle)
        sink.writeBlocking(ShortArray(blockFrames * 2), blockFrames)
        handle.head = 4800
        assertEquals(4800L, sink.consumedFrames)

        // flush 失败：消费基准不动
        handle.flushResult = false
        sink.flush()
        assertEquals(4800L, sink.consumedFrames)

        // flush 成功：以当前读数重建基准
        handle.flushResult = true
        sink.flush()
        assertEquals(0L, sink.consumedFrames)
        handle.head = 9600
        assertEquals(4800L, sink.consumedFrames)
    }

    @Test
    fun `created capacity is reported to core consumers`() {
        val (sink, factory) = sinkFor(FakeHandle())
        sink.writeBlocking(ShortArray(blockFrames * 2), blockFrames)
        assertEquals(19_200L, sink.capacityFrames)
        assertEquals(1, factory.createCalls)
    }

    @Test
    fun `large head advance stays quiet unless underrun increases`() {
        val logger = RecordingLogger()
        val handle = FakeHandle()
        val (sink, _) = sinkFor(handle, logger)
        sink.ensureStarted()

        // 正常批量消费 220ms 缓冲不是设备故障，不应刷 WARNING
        handle.head = 10_560
        assertEquals(10_560L, sink.consumedFrames)
        assertTrue(logger.warnings.isEmpty())

        // 真实 underrun 保留播放头增量，辅助判断消费时序
        handle.head += blockFrames
        handle.underrunCount = 1
        sink.writeBlocking(ShortArray(blockFrames * 2), blockFrames)

        assertEquals(1, logger.warnings.size)
        assertTrue(logger.warnings.single().contains("last head advance=$blockFrames"))
    }

    @Test
    fun `release is terminal and device is released exactly once`() {
        val handle = FakeHandle()
        val (sink, factory) = sinkFor(handle)
        sink.ensureStarted()
        sink.release()

        assertTrue(handle.released)
        assertFalse(sink.started)
        assertEquals(0, sink.writeBlocking(ShortArray(blockFrames * 2), blockFrames))
        sink.ensureStarted()
        sink.pause()
        sink.flush()
        sink.release()
        assertEquals(1, factory.createCalls) // 不重新创建设备
    }
}
