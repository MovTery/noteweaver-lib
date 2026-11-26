// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.lifecycle

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.movtery.noteweaver.audio.InstrumentSampleBank
import com.movtery.noteweaver.audio.NbsPlayState
import com.movtery.noteweaver.audio.NbsPlaybackState
import com.movtery.noteweaver.audio.NbsPlayer
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.platform.android.AndroidNbsPlayerFactory
import com.movtery.noteweaver.platform.android.audio.AudioTrackSink
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 轻量 Activity 播放中间层
 */
class ActivityNbsPlayer @JvmOverloads constructor(
    private val delegate: NbsPlayer,
    private val exclusivePlayback: Boolean = true
) : NbsPlayer, DefaultLifecycleObserver {
    override val state: StateFlow<NbsPlaybackState> get() = delegate.state

    private val lock = Any()

    // 串行化 delegate.load：NbsPlayer.load 返回前就已提交时间线，
    // 后检查代际无法撤回旧提交，只能靠串行 + 临界区代际复查挡住乱序
    private val loadMutex = Mutex()
    private var boundOwner: LifecycleOwner? = null
    private var stateScope: CoroutineScope? = null
    private var lifecycleStarted = false

    /** 由 onStop 暂停（区别于用户显式暂停）；onStart 时据此恢复。 */
    private var pausedByLifecycle = false

    /** 用户显式 pause 后置位：装载回调与自动播放不得越过该闸门发声；显式 play 清除。 */
    private var suppressLifecycleResume = false

    /** 已提交但状态尚未反映为 PLAYING 的播放命令；PLAYING 通知到达时清除。 */
    private var playPending = false
    private var released = false

    /** 互斥仲裁令牌：playLocked 时向 registry 取得，PLAYING 通知到达时据此裁决。 */
    private var exclusiveToken = 0L

    /** 生命周期代际：onStop/onDestroy/release 递增；装载据此判断是否跨越停止边界。 */
    private var lifecycleEpoch = 0L

    /** 装载请求代际：每次 load 递增；loadMutex 临界区内据此丢弃过期请求。 */
    private var latestLoadId = 0L

    init {
        NbsPlayerRegistry.register(this)
    }

    /**
     * 挂载生命周期
     *
     * 对同一 owner 重复调用不会增加 observer 或 collector
     */
    fun attach(owner: LifecycleOwner) {
        if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return
        synchronized(lock) {
            if (released || boundOwner === owner) return

            val previousOwner = boundOwner
            if (previousOwner != null) {
                // rebind 期间旧 owner 不应继续持有 observer/collector 或允许声音越过闸门。
                stopForLifecycleLocked()
                previousOwner.lifecycle.removeObserver(this)
                stateScope?.cancel()
                stateScope = null
            }

            boundOwner = owner
            lifecycleStarted = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            owner.lifecycle.addObserver(this)
            stateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope ->
                scope.launch {
                    state.collect { playback ->
                        val pauseOthers = synchronized(lock) {
                            if (playback.playState == NbsPlayState.PLAYING) {
                                playPending = false
                            }
                            playback.playState == NbsPlayState.PLAYING &&
                                lifecycleStarted && !released && exclusivePlayback
                        }
                        // 携带播放请求令牌仲裁：持更新令牌者获胜，避免互相暂停
                        if (pauseOthers) {
                            val token = synchronized(lock) { exclusiveToken }
                            NbsPlayerRegistry.pauseOthers(this@ActivityNbsPlayer, token)
                        }
                    }
                }
            }
        }
    }

    /** 配置重建后绑定新 Activity，不释放 delegate。 */
    fun rebind(owner: LifecycleOwner) = attach(owner)

    /** 装载谱面。 */
    override suspend fun load(
        song: NbsSong,
        sounds: SoundResolution,
        autoPlay: Boolean
    ): SongTimeline {
        val request: LoadRequest
        synchronized(lock) {
            check(!released) { "Player is released" }
            val id = ++latestLoadId
            request = LoadRequest(id, lifecycleEpoch)
            // 新装载取代旧曲目的恢复意图和尚未确认的播放命令。
            pausedByLifecycle = false
            suppressLifecycleResume = false
            playPending = false
        }

        return loadMutex.withLock {
            synchronized(lock) {
                check(!released) { "Player is released" }
                if (request.id != latestLoadId) {
                    throw CancellationException("Load superseded by a newer selection")
                }
            }

            // NbsPlayer.load 会在返回前提交新时间线；串行化避免旧请求后完成并覆盖新选曲。
            val timeline = delegate.load(song, sounds, autoPlay = false)
            synchronized(lock) {
                if (request.id != latestLoadId || released) return@withLock timeline

                // 必须在此之前读取暂停闸门：装载完成后会清除旧曲的恢复意图。
                val shouldAutoPlay = autoPlay && lifecycleStarted && !suppressLifecycleResume
                suppressLifecycleResume = true
                if (request.epoch != lifecycleEpoch) {
                    // 装载跨过 onStop：delegate 中的新时间线可保留，但不能继承旧曲恢复意图。
                    pausedByLifecycle = false
                    return@withLock timeline
                }
                if (shouldAutoPlay) playLocked()
            }
            timeline
        }
    }

    /** 播放。 */
    override fun play() {
        synchronized(lock) {
            // Activity 未处于 STARTED 时不发声也不建立恢复意图
            if (!released && lifecycleStarted) {
                pausedByLifecycle = false
                playLocked()
            }
        }
    }

    /**
     * 显式暂停
     *
     * 清除生命周期恢复意图并压制 pending autoPlay，回到前台不会自动恢复。
     */
    override fun pause() {
        synchronized(lock) {
            if (released) return
            pausedByLifecycle = false
            suppressLifecycleResume = true
            playPending = false
            delegate.pause()
        }
    }

    // 定位与配置命令直接透传，不受生命周期闸门限制
    override fun seekTick(tick: Int) = delegate.seekTick(tick)

    override fun setLoopEnabled(enabled: Boolean) = delegate.setLoopEnabled(enabled)

    override fun setVolume(volume: Float) = delegate.setVolume(volume)

    override fun setEffects(config: MasterEffectsConfig) = delegate.setEffects(config)

    override fun onStart(owner: LifecycleOwner) {
        synchronized(lock) {
            if (released || owner !== boundOwner) return
            lifecycleStarted = true
            if (pausedByLifecycle) {
                // 只恢复由 [onStop] 暂停的播放，用户主动暂停不自动恢复
                pausedByLifecycle = false
                playLocked()
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        synchronized(lock) {
            if (released || owner !== boundOwner) return
            stopForLifecycleLocked()
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        synchronized(lock) {
            if (released || owner !== boundOwner) return
            if (lifecycleStarted) {
                stopForLifecycleLocked()
            } else {
                lifecycleEpoch++
                playPending = false
            }
            boundOwner = null
            stateScope?.cancel()
            stateScope = null
            owner.lifecycle.removeObserver(this)
        }
    }

    override fun release() {
        val owner: LifecycleOwner?
        synchronized(lock) {
            if (released) return
            released = true
            lifecycleEpoch++
            latestLoadId++
            pausedByLifecycle = false
            suppressLifecycleResume = true
            playPending = false
            lifecycleStarted = false
            owner = boundOwner
            boundOwner = null
            stateScope?.cancel()
            stateScope = null
            owner?.lifecycle?.removeObserver(this)
        }
        NbsPlayerRegistry.unregister(this)
        delegate.release()
    }

    private fun playLocked() {
        suppressLifecycleResume = false
        playPending = true
        // 独占播放时先取得仲裁令牌，PLAYING 通知到达后据此裁决互斥
        if (exclusivePlayback) {
            exclusiveToken = NbsPlayerRegistry.claimExclusive(this)
        }
        delegate.play()
    }

    private fun stopForLifecycleLocked() {
        lifecycleStarted = false
        lifecycleEpoch++
        if (playPending || delegate.state.value.playState == NbsPlayState.PLAYING) {
            playPending = false
            pausedByLifecycle = !suppressLifecycleResume
            delegate.pause()
        }
    }

    /**
     * 装载请求的代际快照
     * @property id 请求序号
     * @property epoch 发起时的生命周期代际
     */
    private data class LoadRequest(val id: Long, val epoch: Long)

    companion object {
        private val sharedBank: InstrumentSampleBank by lazy {
            AndroidNbsPlayerFactory.createSampleBank()
        }

        @JvmStatic
        @JvmOverloads
        fun create(
            owner: LifecycleOwner,
            sampleBank: InstrumentSampleBank = sharedBank,
            logger: NoteWeaverLogger = NoteWeaverLogger.NOOP,
            bufferBlocks: Int = 8,
            exclusivePlayback: Boolean = true
        ): ActivityNbsPlayer {
            val sink = AudioTrackSink(
                bufferBlocks = bufferBlocks,
                logger = logger
            )
            val engine = AndroidNbsPlayerFactory.createEngine(
                sampleBank = sampleBank,
                logger = logger,
                sink = sink
            )
            return ActivityNbsPlayer(engine, exclusivePlayback).apply { attach(owner) }
        }
    }
}
