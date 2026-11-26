// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package com.movtery.noteweaver.platform.android.lifecycle

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.movtery.noteweaver.audio.InstrumentSampleBank
import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.audio.NbsPlayState
import com.movtery.noteweaver.audio.NbsPlaybackState
import com.movtery.noteweaver.audio.NbsPlayer
import com.movtery.noteweaver.audio.NbsPlayerEngine
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ActivityNbsPlayerTest {

    @Before
    fun setUpMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `onStart resumes only playback paused by lifecycle`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()
            delegate.markPlaying()

            owner.stop()
            assertEquals(1, delegate.pauseCount)
            owner.start()
            assertEquals(1, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `explicit pause is not resumed after restart`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()
            delegate.markPlaying()
            player.pause()

            owner.stop()
            owner.start()

            assertEquals(1, delegate.pauseCount)
            assertEquals(0, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `explicit pause is not resumed when state update is still pending`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()
            delegate.markPlaying()
            delegate.updateStateOnPause = false
            player.pause()

            owner.stop()
            owner.start()

            assertEquals(2, delegate.pauseCount)
            assertEquals(0, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `queued play is paused before state reports playing`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()
            player.play()
            assertEquals(NbsPlayState.IDLE, delegate.state.value.playState)

            owner.stop()
            assertEquals(1, delegate.pauseCount)
            owner.start()
            assertEquals(2, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `play while stopped is ignored and does not create resume intent`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            player.play()
            owner.start()

            assertEquals(0, delegate.playCount)
            assertEquals(0, delegate.pauseCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `active autoPlay load delegates false then passes play gate`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()

            player.load(testSong(), emptySounds, autoPlay = true)

            assertEquals(listOf(false), delegate.autoPlayValues)
            assertEquals(1, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `explicit pause during autoPlay load prevents pending play`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()
            val gate = delegate.gateLoad("song")
            val loading = async(start = CoroutineStart.UNDISPATCHED) {
                player.load(testSong(), emptySounds, autoPlay = true)
            }
            assertEquals(1, delegate.loadAttempts)

            player.pause()
            gate.complete(Unit)
            loading.join()

            assertEquals(1, delegate.pauseCount)
            assertEquals(0, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `non autoPlay load does not inherit stale playing state as resume intent`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()
            delegate.markPlaying()
            delegate.updateStateOnLoad = false
            player.load(testSong(), emptySounds, autoPlay = false)

            owner.stop()
            owner.start()

            assertEquals(1, delegate.pauseCount)
            assertEquals(0, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `autoPlay load crossing onStop cannot play after completion or restart`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()
            val gate = delegate.gateLoad("song")
            val loading = async(start = CoroutineStart.UNDISPATCHED) {
                player.load(testSong("song"), emptySounds, autoPlay = true)
            }
            assertEquals(1, delegate.loadAttempts)

            owner.stop()
            gate.complete(Unit)
            loading.join()
            owner.start()

            assertEquals(listOf(false), delegate.autoPlayValues)
            assertEquals(0, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `concurrent loads serialize and stale autoPlay cannot play over newer selection`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val owner = TestLifecycleOwner()
        try {
            player.attach(owner)
            owner.start()
            val firstGate = delegate.gateLoad("first")
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                player.load(testSong("first"), emptySounds, autoPlay = true)
            }
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                player.load(testSong("second"), emptySounds, autoPlay = false)
            }

            assertEquals(1, delegate.loadAttempts)
            firstGate.complete(Unit)
            first.join()
            second.join()

            assertEquals(listOf(false, false), delegate.autoPlayValues)
            assertEquals(listOf("first", "second"), delegate.loadedTitles)
            assertEquals("second", delegate.loadedTitles.last())
            assertEquals(0, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `duplicate attach rebind and release clean up observers and delegate once`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val firstOwner = TestLifecycleOwner()
        val secondOwner = TestLifecycleOwner()
        try {
            player.attach(firstOwner)
            player.attach(firstOwner)
            assertEquals(1, firstOwner.registry.observerCount)
            firstOwner.start()
            delegate.markPlaying()

            player.rebind(secondOwner)
            assertEquals(0, firstOwner.registry.observerCount)
            assertEquals(1, secondOwner.registry.observerCount)
            assertEquals(1, delegate.pauseCount)

            secondOwner.start()
            assertEquals(1, delegate.playCount)
        } finally {
            player.release()
            player.release()
        }
        assertEquals(0, secondOwner.registry.observerCount)
        assertEquals(1, delegate.releaseCount)
    }

    @Test
    fun `destroy detaches without releasing and new owner can rebind`() = runTest {
        val delegate = FakeNbsPlayer()
        val player = ActivityNbsPlayer(delegate, exclusivePlayback = false)
        val firstOwner = TestLifecycleOwner()
        val secondOwner = TestLifecycleOwner()
        try {
            player.attach(firstOwner)
            firstOwner.start()
            delegate.markPlaying()
            firstOwner.stop()
            firstOwner.destroy()

            assertEquals(0, firstOwner.registry.observerCount)
            assertEquals(0, delegate.releaseCount)
            player.rebind(secondOwner)
            secondOwner.start()
            assertEquals(1, delegate.playCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `registry pauses others by token and newer claim wins arbitration`() {
        val first = FakeNbsPlayer()
        val second = FakeNbsPlayer()
        try {
            NbsPlayerRegistry.register(first)
            NbsPlayerRegistry.register(second)
            first.markPlaying()
            second.markPlaying()

            // 迟到的旧令牌仲裁不得暂停持更新令牌的播放器（互相暂停竞态）
            val firstToken = NbsPlayerRegistry.claimExclusive(first)
            val secondToken = NbsPlayerRegistry.claimExclusive(second)
            assertTrue(secondToken > firstToken)
            NbsPlayerRegistry.pauseOthers(first, firstToken)
            assertEquals(0, second.pauseCount)

            // 更新令牌的仲裁暂停旧播放者
            NbsPlayerRegistry.pauseOthers(second, secondToken)
            assertEquals(1, first.pauseCount)
            assertEquals(0, second.pauseCount)

            // 未声明令牌的播放器视为最旧，被任何已声明者裁决
            val third = FakeNbsPlayer()
            try {
                NbsPlayerRegistry.register(third)
                third.markPlaying()
                NbsPlayerRegistry.pauseOthers(second, secondToken)
                assertEquals(1, third.pauseCount)
            } finally {
                NbsPlayerRegistry.unregister(third)
                third.release()
            }

            // 注销后不再参与仲裁
            NbsPlayerRegistry.unregister(first)
            first.markPlaying()
            NbsPlayerRegistry.pauseOthers(second, secondToken)
            assertEquals(1, first.pauseCount)
        } finally {
            NbsPlayerRegistry.unregister(first)
            NbsPlayerRegistry.unregister(second)
            first.release()
            second.release()
        }
    }

    @Test
    fun `late PLAYING emission with stale token does not pause newer claim`() = runTest {
        val first = FakeNbsPlayer()
        val second = FakeNbsPlayer()
        val playerA = ActivityNbsPlayer(first, exclusivePlayback = true)
        val playerB = ActivityNbsPlayer(second, exclusivePlayback = true)
        val ownerA = TestLifecycleOwner()
        val ownerB = TestLifecycleOwner()
        try {
            playerA.attach(ownerA)
            playerB.attach(ownerB)
            ownerA.start()
            ownerB.start()

            playerA.play()
            first.markPlaying()
            playerB.play()
            second.markPlaying() // B 的仲裁暂停 A
            assertEquals(1, first.pauseCount)

            // A 的 PLAYING 重新发出（如状态重发）：旧令牌不得暂停更新的 B
            first.markPlayingAgain()
            assertEquals(0, second.pauseCount)
        } finally {
            playerA.release()
            playerB.release()
            first.release()
            second.release()
        }
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry

        init {
            registry.currentState = Lifecycle.State.CREATED
        }

        fun start() = registry.handleLifecycleEvent(Lifecycle.Event.ON_START)

        fun stop() = registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)

        fun destroy() = registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }

    private class FakeNbsPlayer : NbsPlayer {
        private val _state = MutableStateFlow(NbsPlaybackState())
        override val state: StateFlow<NbsPlaybackState> = _state.asStateFlow()

        /* 只用于构造真实 SongTimeline；播放命令由本 fake 拦截，sink 不连接设备。 */
        private val timelineEngine = NbsPlayerEngine(
            bank = InstrumentSampleBank(decoder = { null }),
            sink = FakeSink
        )

        private val loadGates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val autoPlayValues = mutableListOf<Boolean>()
        val loadedTitles = mutableListOf<String>()
        var updateStateOnLoad = true
        var updateStateOnPause = true
        var loadAttempts = 0
            private set
        var playCount = 0
            private set
        var pauseCount = 0
            private set
        var releaseCount = 0
            private set

        fun gateLoad(title: String): CompletableDeferred<Unit> =
            CompletableDeferred<Unit>().also { loadGates[title] = it }

        override suspend fun load(
            song: NbsSong,
            sounds: SoundResolution,
            autoPlay: Boolean
        ): SongTimeline {
            loadAttempts++
            autoPlayValues += autoPlay
            loadGates.remove(song.title)?.await()
            return timelineEngine.load(song, sounds, autoPlay = false).also {
                loadedTitles += song.title
                if (updateStateOnLoad) {
                    _state.value = _state.value.copy(playState = NbsPlayState.STOPPED)
                }
            }
        }

        override fun play() {
            playCount++
        }

        override fun pause() {
            pauseCount++
            if (updateStateOnPause && _state.value.playState == NbsPlayState.PLAYING) {
                _state.value = _state.value.copy(playState = NbsPlayState.PAUSED)
            }
        }

        override fun seekTick(tick: Int) = Unit

        override fun setLoopEnabled(enabled: Boolean) = Unit

        override fun setVolume(volume: Float) = Unit

        override fun setEffects(config: MasterEffectsConfig) = Unit

        override fun release() {
            releaseCount++
            timelineEngine.release()
        }

        fun markPlaying() {
            _state.value = _state.value.copy(playState = NbsPlayState.PLAYING)
        }

        /** 重新发出不同的 PLAYING 状态，模拟迟到/重发的互斥仲裁 */
        fun markPlayingAgain() {
            _state.value = _state.value.copy(
                playState = NbsPlayState.PLAYING,
                playedFrames = _state.value.playedFrames + 1
            )
        }
    }

    private object FakeSink : NbsAudioSink {
        override val consumedFrames: Long = 0
        override val capacityFrames: Long = SongTimeline.BLOCK_FRAMES.toLong()
        override val started: Boolean = false
        override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int = frameCount
        override fun ensureStarted() = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun release() = Unit
    }

    private companion object {
        val emptySounds = SoundResolution(emptyList())

        fun testSong(title: String = "song") = NbsSong(
            version = 5,
            lengthTicks = 4,
            layerCount = 0,
            title = title,
            tempo = 10f,
            loop = false,
            maxLoopCount = 0,
            loopStartTick = 0,
            layers = emptyMap(),
            customInstruments = emptyList()
        )
    }
}
