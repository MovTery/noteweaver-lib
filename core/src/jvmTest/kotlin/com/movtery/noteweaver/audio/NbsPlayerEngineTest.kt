// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.format.NbsLayer
import com.movtery.noteweaver.format.NbsNote
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.sound.InstrumentSound
import com.movtery.noteweaver.sound.SoundResolution
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport

/** 引擎级集成测试：真实混音线程 + 假 PCM 输出与假解码器，覆盖装载即播到释放的全流程 */
class NbsPlayerEngineTest {

    /** 假 PCM 输出：写入即记账，按块延时模拟设备节流；可限制单次接受帧数。 */
    private class FakeSink(
        private val writeDelayMs: Long = 2,
        private val maxFramesPerWrite: Int = Int.MAX_VALUE
    ) : NbsAudioSink {
        init {
            require(maxFramesPerWrite > 0)
        }

        override var consumedFrames = 0L
            private set
        override val capacityFrames: Long = 19_200L
        override var started = false
            private set
        var totalWritten = 0L
            private set
        var pcmHash = 1L
            private set
        val flushCount = AtomicInteger(0)
        var writeCalls = 0
            private set
        var failWrites = false
        var released = false
            private set

        override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
            writeCalls++
            if (failWrites) return 0
            Thread.sleep(writeDelayMs)
            val written = minOf(frameCount, maxFramesPerWrite)
            totalWritten += written
            consumedFrames += written
            for (index in 0 until written * SongTimeline.CHANNELS) {
                pcmHash = pcmHash * 31 + (pcm[index].toInt() and 0xFFFF)
            }
            return written
        }

        override fun ensureStarted() {
            started = true
        }

        override fun pause() {
            started = false
        }

        override fun flush() {
            started = false
            flushCount.incrementAndGet()
            consumedFrames = 0L
        }

        override fun release() {
            started = false
            released = true
        }
    }

    /** 模拟不响应中断、只在 release 后解除的阻塞设备写 */
    private class BlockingSink : NbsAudioSink {
        @Volatile
        var released = false
            private set

        @Volatile
        var blockedInWrite = false
            private set

        override var consumedFrames = 0L
            private set
        override val capacityFrames: Long = 19_200L
        override var started = false
            private set

        override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
            blockedInWrite = true
            started = true
            // parkNanos 会在中断时返回但循环继续，模拟“忽略中断”的死写；只有 release 能解除
            while (!released) {
                LockSupport.parkNanos(20_000_000L)
            }
            blockedInWrite = false
            return 0
        }

        override fun ensureStarted() {
            started = true
        }

        override fun pause() {
            started = false
        }

        override fun flush() {
            started = false
        }

        override fun release() {
            released = true
            started = false
        }
    }

    private val fakeDecoder = NbsSampleDecoder { DecodedSample(FloatArray(480) { 0.5f }, 48_000) }

    private fun song(lengthTicks: Int, tempo: Float = 10f): Pair<NbsSong, SoundResolution> {
        val layers = mapOf(
            0 to NbsLayer(0, "", 100, 100,
                (0 until lengthTicks).associateWith { NbsNote(0, 45, 100, 100, 0) })
        )
        val song = NbsSong(
            version = 5, lengthTicks = lengthTicks, layerCount = 1,
            title = "t$lengthTicks", author = "", originalAuthor = "", description = "",
            tempo = tempo, loop = false, maxLoopCount = 0, loopStartTick = 0,
            layers = layers, customInstruments = emptyList()
        )
        val sounds = SoundResolution(
            sounds = listOf(InstrumentSound(0, "fake".toPath())),
            missing = emptySet()
        )
        return song to sounds
    }

    private fun engine(sink: FakeSink) =
        NbsPlayerEngine(InstrumentSampleBank(decoder = fakeDecoder), sink)

    @Test
    fun `load with autoplay plays through to the end`() = runBlocking {
        val sink = FakeSink()
        val engine = engine(sink)
        val (song, sounds) = song(40)

        // 先订阅再装载：假输出下播放推进极快，避免错过状态窗口
        val finished = async {
            withTimeout(10_000) {
                engine.state.first { it.playState == NbsPlayState.STOPPED && it.totalTicks == 40 }
            }
        }
        engine.load(song, sounds, autoPlay = true)
        val endState = finished.await()

        assertEquals(1L, endState.naturalEndSequence)
        val endFrame = (40 * SongTimeline.OUTPUT_RATE / 10.0).toLong()
        assertTrue("written ${sink.totalWritten} >= endFrame $endFrame", sink.totalWritten >= endFrame)
        engine.release()
    }

    @Test
    fun `partial writes preserve the exact PCM sequence`() = runBlocking {
        val fullSink = FakeSink(writeDelayMs = 0)
        val partialSink = FakeSink(writeDelayMs = 0, maxFramesPerWrite = 600)
        val fullEngine = engine(fullSink)
        val partialEngine = engine(partialSink)
        val (song, sounds) = song(8)

        try {
            fullEngine.load(song, sounds, autoPlay = true)
            withTimeout(10_000) { fullEngine.state.first { it.naturalEndSequence == 1L } }
            partialEngine.load(song, sounds, autoPlay = true)
            withTimeout(10_000) { partialEngine.state.first { it.naturalEndSequence == 1L } }

            val expectedFrames = (8 * SongTimeline.OUTPUT_RATE / 10 + SongTimeline.TAIL_FRAMES).toLong()
            assertEquals(expectedFrames, partialSink.totalWritten)
            assertEquals(fullSink.totalWritten, partialSink.totalWritten)
            assertEquals(fullSink.pcmHash, partialSink.pcmHash)
            assertTrue(partialSink.writeCalls > fullSink.writeCalls)
        } finally {
            fullEngine.release()
            partialEngine.release()
        }
    }

    @Test
    fun `pause and resume keep the song alive`() = runBlocking {
        val sink = FakeSink(writeDelayMs = 5)
        val engine = engine(sink)
        val (song, sounds) = song(400) // 足够长：假输出下也不会在操作间隙播完

        val playing = async { withTimeout(10_000) { engine.state.first { it.playState == NbsPlayState.PLAYING } } }
        engine.load(song, sounds, autoPlay = true)
        playing.await()

        engine.pause()
        withTimeout(10_000) { engine.state.first { it.playState == NbsPlayState.PAUSED } }
        // 状态回调先于设备动作发出：等设备真正暂停
        withTimeout(10_000) { while (sink.started) kotlinx.coroutines.delay(10) }

        engine.play()
        withTimeout(10_000) { engine.state.first { it.playState == NbsPlayState.PLAYING } }
        withTimeout(10_000) { while (!sink.started) kotlinx.coroutines.delay(10) }
        engine.release()
    }

    @Test
    fun `switching song while playing flushes and plays the new one`() = runBlocking {
        val sink = FakeSink(writeDelayMs = 5)
        val engine = engine(sink)
        val (songA, soundsA) = song(400)

        val playing = async { withTimeout(10_000) { engine.state.first { it.playState == NbsPlayState.PLAYING } } }
        engine.load(songA, soundsA, autoPlay = true)
        playing.await()

        val (songB, soundsB) = song(10)
        val switched = async {
            withTimeout(10_000) {
                engine.state.first { it.playState == NbsPlayState.PLAYING && it.totalTicks == 10 }
            }
        }
        engine.load(songB, soundsB, autoPlay = true)
        switched.await()

        assertTrue(sink.flushCount.get() >= 2)
        engine.release()
    }

    @Test
    fun `replay restarts after natural finish`() = runBlocking {
        val sink = FakeSink()
        val engine = engine(sink)
        val (song, sounds) = song(8)

        val finished = async {
            withTimeout(10_000) {
                engine.state.first { it.playState == NbsPlayState.STOPPED && it.totalTicks == 8 }
            }
        }
        engine.load(song, sounds, autoPlay = true)
        finished.await()

        val replaying = async { withTimeout(10_000) { engine.state.first { it.playState == NbsPlayState.PLAYING } } }
        engine.play() // 自然结束后再播放 = 重播
        replaying.await()
        engine.release()
    }

    @Test
    fun `decode failure leaves silent instrument without crashing`() = runBlocking {
        val sink = FakeSink()
        val failingBank = InstrumentSampleBank(decoder = { null })
        val engine = NbsPlayerEngine(failingBank, sink)
        val (song, sounds) = song(4)

        val finished = async {
            withTimeout(10_000) {
                engine.state.first { it.playState == NbsPlayState.STOPPED && it.totalTicks == 4 }
            }
        }
        engine.load(song, sounds, autoPlay = true)
        val state = finished.await()

        assertEquals(0, state.decodedSamples)
        assertEquals(1, state.totalSamples)
        engine.release()
    }

    @Test
    fun `cancelling immediately before mixer submit does not load`() = runBlocking {
        val sink = FakeSink()
        val timelineStarted = CountDownLatch(1)
        val finishTimeline = CountDownLatch(1)
        val logger = object : NoteWeaverLogger {
            override fun info(tag: String, message: String) {
                if (message.startsWith("load ")) {
                    timelineStarted.countDown()
                    check(finishTimeline.await(10, TimeUnit.SECONDS)) { "timeline gate timed out" }
                }
            }

            override fun warning(tag: String, message: String) = Unit
        }
        val engine = NbsPlayerEngine(
            bank = InstrumentSampleBank(decoder = fakeDecoder),
            sink = sink,
            logger = logger
        )
        val (song, sounds) = song(4)
        val loading = launch(Dispatchers.Default) { engine.load(song, sounds, autoPlay = true) }
        try {
            assertTrue("load did not reach timeline gate", timelineStarted.await(10, TimeUnit.SECONDS))
            loading.cancel()
            finishTimeline.countDown()
            loading.join()
            delay(300) // 给错误实现足够时间消费已提交 LoadCommand。

            assertEquals(NbsPlayState.IDLE, engine.state.value.playState)
            assertEquals(0, engine.state.value.totalTicks)
            assertEquals(0L, sink.totalWritten)
        } finally {
            finishTimeline.countDown()
            loading.cancelAndJoin()
            engine.release()
        }
    }

    @Test
    fun `sustained zero-progress writes enter ERROR and stop scheduling`() = runBlocking {
        val sink = FakeSink()
        sink.failWrites = true
        val engine = engine(sink)
        val (song, sounds) = song(400)

        val errored = async {
            withTimeout(10_000) { engine.state.first { it.playState == NbsPlayState.ERROR } }
        }
        engine.load(song, sounds, autoPlay = true)
        val state = errored.await()

        assertTrue("unexpected error: ${state.error}", state.error != null)
        // 故障后调度停止：写入尝试次数恰为阈值，不再空转
        assertEquals(NbsMixerCore.WRITE_FAULT_LIMIT.toLong(), sink.writeCalls.toLong())
        engine.release()
    }

    @Test
    fun `manual play after device error retries and plays through`() = runBlocking {
        val sink = FakeSink(writeDelayMs = 1)
        sink.failWrites = true
        val engine = engine(sink)
        val (song, sounds) = song(8)
        engine.load(song, sounds, autoPlay = true)
        withTimeout(10_000) { engine.state.first { it.playState == NbsPlayState.ERROR } }

        // 设备恢复：手动播放重试成功并自然播完
        sink.failWrites = false
        val finished = async {
            withTimeout(10_000) {
                engine.state.first {
                    it.playState == NbsPlayState.STOPPED && it.naturalEndSequence == 1L
                }
            }
        }
        engine.play()
        finished.await()
        engine.release()
    }

    @Test
    fun `release falls back to sink release when mixer thread is stuck in blocking write`() = runBlocking {
        val sink = BlockingSink()
        val engine = NbsPlayerEngine(InstrumentSampleBank(decoder = fakeDecoder), sink)
        val (song, sounds) = song(400)
        val loading = launch(Dispatchers.Default) { engine.load(song, sounds, autoPlay = true) }
        loading.join()

        // 等混音线程卡进阻塞写
        withTimeout(10_000) { while (!sink.blockedInWrite) delay(10) }

        val start = System.currentTimeMillis()
        engine.release()
        val elapsed = System.currentTimeMillis() - start

        assertTrue("sink was not released by fallback", sink.released)
        assertTrue("release took too long: ${elapsed}ms", elapsed < 6000)
    }
}
