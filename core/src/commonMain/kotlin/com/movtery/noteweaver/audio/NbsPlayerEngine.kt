// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 引擎级播放状态。 */
enum class NbsPlayState {
    /** 尚未装载任何谱面。 */
    IDLE,
    /** 播放中（含曲尾余音淡出阶段）。 */
    PLAYING,
    /** 暂停中，进度保留。 */
    PAUSED,
    /** 已停止：自然播完，或装载后尚未开始播放。 */
    STOPPED,
    /** 设备故障：写入持续无进展已停止调度；手动播放或重新装载可重试设备。 */
    ERROR
}

/** 对外播放状态 */
data class NbsPlaybackState(
    val playState: NbsPlayState = NbsPlayState.IDLE,
    /**
     * 上一状态是否自然播完（区别于 seek/切歌导致的停止）。
     * 仅为兼容保留；检测自然结束应改用 [naturalEndSequence] 比较序号。
     */
    val naturalEnded: Boolean = false,
    /** 自然结束序号；每次曲尾递增，在播放器生命周期内保持单调，避免 StateFlow 合流丢事件。 */
    val naturalEndSequence: Long = 0L,
    /** 谱面有效 tick 数。 */
    val totalTicks: Int = 0,
    /** 当前可听到的 tick 位置。 */
    val currentTick: Int = 0,
    /** 当前可听到的谱面帧位置（调度游标减去未消费缓冲）。 */
    val playedFrames: Long = 0L,
    /** 是否启用谱面声明的曲内循环。 */
    val loopEnabled: Boolean = false,
    /** 剩余循环次数；null = 未启用曲内循环，0 = 无限循环。 */
    val loopRemaining: Int? = null,
    /** 成功解码的音源数。 */
    val decodedSamples: Int = 0,
    /** 谱面解析到的音源总数（解码失败者播放时静音）。 */
    val totalSamples: Int = 0,
    /** 最近一次设备故障的原因；仅在 [NbsPlayState.ERROR] 下非空。 */
    val error: String? = null,
)

private const val TAG = "NbsPlayer"

/**
 * NBS 播放引擎门面：挂起装载音源、驱动混音线程、以 [StateFlow] 暴露状态。
 * 平台音频设备与解码器由接入层注入。
 *
 * 线程约定：[load] 应在调用方协程中挂起（解码在 bank 内完成）；
 * 其余命令方法线程安全（入队后立即返回）；[release] 阻塞等待混音线程退出。
 */
class NbsPlayerEngine(
    private val bank: InstrumentSampleBank,
    private val sink: NbsAudioSink,
    configureAudioThread: () -> Unit = {},
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsPlayer {
    private val _state = MutableStateFlow(NbsPlaybackState())
    override val state: StateFlow<NbsPlaybackState> = _state.asStateFlow()

    private val loop = MixerLoop(
        sink = sink,
        queue = MixerCommandQueue(),
        onState = { _state.value = it },
        configureAudioThread = configureAudioThread,
        logger = logger
    )
    private val mixer = createMixerHost(loop)

    init {
        mixer.start()
    }

    /**
     * 挂起装载谱面：预热音源缓存后提交装载命令。
     * 取消本次协程时不会把未完成装载提交给混音线程。
     */
    override suspend fun load(
        song: NbsSong,
        sounds: SoundResolution,
        autoPlay: Boolean
    ): SongTimeline {
        if (song.customInstruments.isNotEmpty()) {
            val declared = song.customInstruments.joinToString {
                "[${it.index}] ${it.name} -> ${it.file}"
            }
            logger.info(TAG, "custom instruments declared: $declared")
        }
        val samples = coroutineScope {
            // 并发装载全部音源：bank 合并同文件请求，不同文件互不阻塞
            sounds.sounds.map { sound ->
                async { sound.instrument to bank.getSample(sound) }
            }.awaitAll()
        }.toMap()
        currentCoroutineContext().ensureActive()
        logger.info(
            TAG,
            "load ${song.title}: resolved=${sounds.sounds.size}, missing=${sounds.missing.size}, " +
                "decoded=${samples.count { it.value != null }}, autoPlay=$autoPlay"
        )
        val timeline = buildTimeline(
            song = song,
            sounds = sounds.sounds.associateBy { it.instrument },
            logger = logger
        )
        currentCoroutineContext().ensureActive()
        loop.submit(LoadCommand(timeline, samples, autoPlay))
        return timeline
    }

    /** 以不自动播放的方式装载谱面。 */
    suspend fun load(song: NbsSong, sounds: SoundResolution): SongTimeline =
        load(song, sounds, autoPlay = false)

    override fun play() {
        loop.submit(PlayCommand)
    }

    override fun pause() {
        loop.submit(PauseCommand)
    }

    /** 跳转到指定 tick；先乐观更新本地状态，实际生效由混音线程确认。 */
    override fun seekTick(tick: Int) {
        val current = _state.value
        _state.value = current.copy(
            currentTick = tick.coerceIn(0, (current.totalTicks - 1).coerceAtLeast(0))
        )
        loop.submit(SeekCommand(tick))
    }

    /** 是否启用谱面声明的曲内循环，无曲内循环的谱面不会被强制循环。 */
    override fun setLoopEnabled(enabled: Boolean) {
        loop.submit(SetLoopEnabledCommand(enabled))
    }

    /** 设置主输出音量（0-1）。 */
    override fun setVolume(volume: Float) {
        loop.submit(VolumeCommand(volume))
    }

    /** 整体替换母线效果台配置；混音线程在块边界换用。 */
    override fun setEffects(config: MasterEffectsConfig) {
        loop.submit(SetEffectsCommand(config))
    }

    /**
     * 终态释放：提交停止命令并等待混音线程退出（sink 在其 finally 中释放）。
     * 阻塞写不响应停止导致 join 超时时，由调用线程直接 [NbsAudioSink.release]（幂等）
     * 解除阻塞写，混音线程随后在 finally 中退出；设备的第二次释放是空操作。
     */
    override fun release() {
        loop.submit(ReleaseCommand)
        loop.requestStop()
        if (!mixer.join(2000)) {
            // 阻塞写不响应中断：从调用线程释放设备（幂等）解除阻塞，线程随后退出
            logger.warning(TAG, "mixer thread did not exit in time, releasing sink from caller thread")
            sink.release()
            mixer.join(1000)
        }
    }
}
