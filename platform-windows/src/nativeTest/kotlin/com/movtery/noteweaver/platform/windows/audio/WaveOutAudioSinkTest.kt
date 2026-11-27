// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** fake 设备驱动的 waveOut sink 语义测试：提交记账、阻塞收割、flush 基准与释放终态。 */
class WaveOutAudioSinkTest {

    /** 受控 fake：槽位固定 2 个、每槽 2400 帧；手动推进完成帧数模拟设备播放。 */
    private class FakeWaveOutHandle : WaveOutHandle {
        var openResult = true
        var restartResult = true
        var pauseResult = true
        var resetResult = true
        var failSubmitTimes = 0
        var submittedFrames = 0L
        var completedFrames: Long = 0L
        var closed = false
            private set

        override fun open(): Boolean = openResult
        override fun restart(): Boolean = restartResult
        override fun pause(): Boolean = pauseResult
        override fun reset(): Boolean {
            // reset 丢弃未播与未收割数据，槽位全部空闲，与真实 waveOutReset 对齐
            submittedFrames = 0L
            completedFrames = 0L
            return resetResult
        }

        override fun submit(bytes: ByteArray, byteCount: Int): Boolean {
            if (failSubmitTimes > 0) {
                failSubmitTimes--
                return false
            }
            if (submittedFrames * 4 + byteCount > capacityBytes()) return false
            submittedFrames += byteCount / 4L
            return true
        }

        override fun busySlots(): Int = (submittedFrames / SongTimeline.BLOCK_FRAMES).toInt()

        override fun totalSlots(): Int = 2

        override fun maxFramesPerSlot(): Int = SongTimeline.BLOCK_FRAMES

        override fun pollCompletedFrames(): Long {
            val frames = completedFrames
            if (frames > 0) {
                // 收割释放对应槽位
                completedFrames = 0L
                submittedFrames = (submittedFrames - frames).coerceAtLeast(0L)
            }
            return frames
        }

        override fun waitForCompletion(timeoutMillis: Int): Boolean = true

        override fun close() {
            closed = true
        }

        private fun capacityBytes(): Long = SongTimeline.BLOCK_FRAMES * 4L * 2
    }

    private fun sinkFor(handle: FakeWaveOutHandle): WaveOutAudioSink =
        WaveOutAudioSink(handle = handle, logger = NoteWeaverLogger.NOOP)

    @Test
    fun `failed open reports zero progress`() {
        val handle = FakeWaveOutHandle().apply { openResult = false }
        val sink = sinkFor(handle)
        assertEquals(0, sink.writeBlocking(ShortArray(SongTimeline.BLOCK_FRAMES * 2), SongTimeline.BLOCK_FRAMES))
    }

    @Test
    fun `writes are accepted and consumption tracks completed slots`() {
        val handle = FakeWaveOutHandle()
        val sink = sinkFor(handle)
        val block = SongTimeline.BLOCK_FRAMES

        assertEquals(block, sink.writeBlocking(ShortArray(block * 2), block))
        assertEquals(block.toLong(), handle.submittedFrames)
        assertEquals(0L, sink.consumedFrames) // 未完成不计数

        handle.completedFrames = 300L
        assertEquals(300L, sink.consumedFrames)
    }

    @Test
    fun `full slots block until completion frees capacity`() {
        val handle = FakeWaveOutHandle()
        val sink = sinkFor(handle)
        val block = SongTimeline.BLOCK_FRAMES

        // 两个槽位写满
        assertEquals(block, sink.writeBlocking(ShortArray(block * 2), block))
        assertEquals(block, sink.writeBlocking(ShortArray(block * 2), block))
        assertEquals(2, handle.busySlots())

        // 第三个块：无空闲槽位，等待后收割完成帧继续
        handle.completedFrames = block.toLong()
        assertEquals(block, sink.writeBlocking(ShortArray(block * 2), block))
        assertEquals(block.toLong(), sink.consumedFrames)
    }

    @Test
    fun `failed submit returns accepted frames`() {
        val handle = FakeWaveOutHandle().apply { failSubmitTimes = 99 }
        val sink = sinkFor(handle)

        assertEquals(0, sink.writeBlocking(ShortArray(SongTimeline.BLOCK_FRAMES * 2), SongTimeline.BLOCK_FRAMES))
    }

    @Test
    fun `pause failure keeps started and flush rebuilds basis`() {
        val handle = FakeWaveOutHandle()
        val sink = sinkFor(handle)
        val block = SongTimeline.BLOCK_FRAMES

        sink.writeBlocking(ShortArray(block * 2), block)
        sink.ensureStarted()
        assertTrue(sink.started)

        handle.pauseResult = false
        sink.pause()
        assertTrue(sink.started) // 失败保留 started 供重试

        handle.pauseResult = true
        handle.completedFrames = 500L
        sink.flush() // reset 清 pending + 消费基准归零
        assertFalse(sink.started)
        assertEquals(0L, sink.consumedFrames)
    }

    @Test
    fun `release is terminal and later writes do not reopen`() {
        val handle = FakeWaveOutHandle()
        val sink = sinkFor(handle)
        sink.ensureStarted()
        sink.release()

        assertTrue(handle.closed)
        assertFalse(sink.started)
        assertEquals(0, sink.writeBlocking(ShortArray(SongTimeline.BLOCK_FRAMES * 2), SongTimeline.BLOCK_FRAMES))
        sink.ensureStarted()
        sink.pause()
        sink.flush()
        sink.release()
        assertEquals(1, if (handle.closed) 1 else 0)
    }
}
