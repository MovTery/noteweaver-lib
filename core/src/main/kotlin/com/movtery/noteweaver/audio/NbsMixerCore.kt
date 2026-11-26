// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.audio.effects.MasterEffectChain
import com.movtery.noteweaver.audio.effects.SmoothedFloat
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private const val WRITE_FAULT_MESSAGE = "audio device stalled: write made no progress"

/** 混音内部状态 */
enum class MixState {
    /** 待机中 */
    IDLE,
    /** 已准备，还未开始播放 */
    READY,
    /** 播放中 */
    PLAYING,
    /** 暂停中 */
    PAUSED,
    /** 尾音淡出中（仍在播放中） */
    RING_OUT,
    /** 已完成播放，停止 */
    FINISHED,
    /** 设备故障，停止，等待手动恢复 */
    FAULT
}

/** 命令处理后需要混音线程对输出设备执行的动作 */
enum class SinkOp { NONE, PAUSE, FLUSH }

/** 一个正在发声的音符：混音块边界不截断它，每块从上次进度续写 */
class Voice(
    /** 单声道源样本。 */
    val pcm: FloatArray,
    /** 采样推进速率：含源→输出重采样与音高换算。 */
    val rate: Float,
    /** 预计算左声道增益。 */
    val gainL: Float,
    /** 预计算右声道增益。 */
    val gainR: Float,
    /** 在源样本中的播放进度（帧） */
    var srcIdx: Float = 0f
)

/**
 * NBS 混音核心：装载谱面时间线、逐块调度与渲染、母线效果与限幅。
 *
 * 非线程安全——只由混音线程（[NbsMixerThread]）单点访问；
 * 命令经 [handleCommand] 处理，状态通过 [onState] 回调发出。
 */
class NbsMixerCore(
    /** 播放器状态变更反馈 */
    private val onState: (NbsPlaybackState) -> Unit,
    /** 同时发声的音符上限；超限时偷用最接近播完的 voice（截尾音最不易察觉） */
    private val maxVoices: Int = DEFAULT_MAX_VOICES,
) {
    var timeline: SongTimeline? = null
        private set
    var mixState = MixState.IDLE
        private set
    /** 调度游标，谱面时间线帧位置 */
    var songFrame = 0L
        private set
    /** 主音量目标（0-1）；实际增益经 [SmoothedFloat] 平滑逼近，避免爆音。 */
    var masterVolume = 1f
        private set
    private val smoothedVolume = SmoothedFloat(1f)
    /** 剩余循环次数（maxLoopCount=0 的无限循环不递减）。 */
    var loopsLeft = 0
        private set
    /** 当前生效的曲内循环开关（命令请求与谱面声明的合取）。 */
    var loopEnabled = false
        private set
    private var ringEndFrame = 0L
    private var lastVoiceActiveFrame = 0L
    private var decodedSamples = 0
    private var totalSamples = 0

    /**
     * 自然结束单调序号：每次进入 FINISHED 递增；装载与重播不重置，
     * 播放器生命周期内单调。消费方比较序号检测自然结束边沿，
     * 不依赖可能被 StateFlow 合流的 PLAYING→STOPPED 顺序
     * （见 [NbsPlaybackState.naturalEndSequence]）。
     */
    private var naturalEndSequence = 0L

    /** 设备写入零进展的连续次数；达到 [writeFaultLimit] 进入 [MixState.FAULT]。 */
    private var zeroProgressBlocks = 0

    /** 故障判定阈值注入点：默认连续 3 次零进展。 */
    internal var writeFaultLimit = WRITE_FAULT_LIMIT

    /** 最近一次设备故障原因；仅在 FAULT 下非空，装载/恢复播放时清除。 */
    private var errorMessage: String? = null

    /** 实际写入设备的帧数 */
    var writtenFrames = 0L
        private set

    /** 实际写入设备的帧数；用于等待设备排空 */
    var outputFrames = 0L
        private set

    /** 设备已播完的帧数，由混音线程在每次写后回填 */
    var consumedFrames = 0L

    /** 当前渲染块已被设备接受的帧数；写齐整块后才确认自然结束。 */
    private var blockWrittenFrames = 0

    /** 音源表：按槽位直取（0~15 原版音色、16+ 自定义音色），null = 解码失败静音 */
    private var sampleCache: Array<DecodedSample?> = emptyArray()

    /** 仍在发声、需要跨块续写的音符 */
    internal val voices = ArrayList<Voice>()

    /** 限幅器当前增益（快攻慢放） */
    internal var limiterGain = 1f
        private set

    /** 已触发的音符总数（诊断用） */
    internal var triggeredNotes = 0
        private set

    private val bufL = FloatArray(SongTimeline.BLOCK_FRAMES)
    private val bufR = FloatArray(SongTimeline.BLOCK_FRAMES)

    private val effectChain = MasterEffectChain(SongTimeline.OUTPUT_RATE)

    val isPlaying: Boolean get() = mixState == MixState.PLAYING || mixState == MixState.RING_OUT

    /** 处理控制命令，返回混音线程需对输出设备执行的动作 */
    fun handleCommand(command: PlayerCommand): SinkOp = when (command) {
        is LoadCommand -> handleLoad(command)
        PlayCommand -> handlePlay()
        PauseCommand -> handlePause()
        is SeekCommand -> handleSeek(command.tick)
        is SetLoopEnabledCommand -> {
            loopEnabled = command.enabled && timeline?.loopEnabled == true
            emitState()
            SinkOp.NONE
        }
        is VolumeCommand -> {
            masterVolume = command.volume.coerceIn(0f, 1f)
            smoothedVolume.setTarget(masterVolume, timeline == null)
            SinkOp.NONE
        }
        is SetEffectsCommand -> {
            effectChain.apply(command.config)
            SinkOp.NONE
        }
        ReleaseCommand -> SinkOp.NONE // 线程级停止由混音线程自行处理
    }

    /**
     * 装载谱面：重置调度与发声状态，旧流立即作废（返回 [SinkOp.FLUSH]）。
     * [LoadCommand.autoPlay] 为 true 时直接进入播放态（对齐 NBS 打开谱面即播放的切歌语义）。
     */
    private fun handleLoad(command: LoadCommand): SinkOp {
        timeline = command.timeline
        val cache = arrayOfNulls<DecodedSample?>((command.samples.keys.maxOrNull() ?: -1) + 1)
        command.samples.forEach { (slot, sample) -> cache[slot] = sample }
        sampleCache = cache
        decodedSamples = command.samples.count { it.value != null }
        totalSamples = command.samples.size
        loopsLeft = command.timeline.maxLoopCount
        loopEnabled = command.timeline.loopEnabled
        voices.clear()
        limiterGain = 1f
        effectChain.reset()
        songFrame = 0L
        lastVoiceActiveFrame = 0L
        zeroProgressBlocks = 0
        errorMessage = null
        resetStreamCounters()
        mixState = if (command.autoPlay) MixState.PLAYING else MixState.READY
        emitState()
        return SinkOp.FLUSH
    }

    /** 新音频流起点：写/读游标随 sink flush 一并归零 */
    private fun resetStreamCounters() {
        writtenFrames = 0L
        outputFrames = 0L
        consumedFrames = 0L
        blockWrittenFrames = 0
    }

    private fun handlePlay(): SinkOp {
        val tl = timeline ?: return SinkOp.NONE
        return when (mixState) {
            MixState.PAUSED -> {
                mixState = MixState.PLAYING
                emitState()
                SinkOp.NONE // 缓冲保留，线程在下次写后开播
            }
            // 故障后手动播放：重试设备，调度从暂停位置继续
            MixState.FAULT -> {
                mixState = MixState.PLAYING
                zeroProgressBlocks = 0
                errorMessage = null
                emitState()
                SinkOp.NONE
            }
            MixState.READY, MixState.FINISHED -> {
                if (songFrame >= tl.endFrame) {
                    // 自然结束后再播放 = 重播
                    songFrame = 0L
                    loopsLeft = tl.maxLoopCount
                }
                mixState = MixState.PLAYING
                resetStreamCounters()
                emitState()
                SinkOp.FLUSH
            }
            else -> SinkOp.NONE
        }
    }

    private fun handlePause(): SinkOp {
        if (isPlaying) {
            mixState = MixState.PAUSED
            emitState()
            return SinkOp.PAUSE
        }
        return SinkOp.NONE
    }

    private fun handleSeek(tick: Int): SinkOp {
        val tl = timeline ?: return SinkOp.NONE
        songFrame = tl.frameOfTick(tick).coerceIn(0L, tl.endFrame)
        // seek 后旧音符的续写位置已失效；缓冲内是旧位置音频，丢弃
        voices.clear()
        effectChain.reset()
        val wasPlaying = isPlaying
        if (mixState == MixState.RING_OUT || mixState == MixState.FINISHED) {
            mixState = MixState.READY
        }
        val flush = wasPlaying || mixState == MixState.PAUSED
        if (flush) resetStreamCounters()
        emitState()
        return if (flush) SinkOp.FLUSH else SinkOp.NONE
    }

    /** 渲染一个混音块到 [out]；块内跨越循环点或曲尾时分段调度，物理流保持连续 */
    fun renderBlock(out: ShortArray) {
        val tl = timeline ?: return

        Arrays.fill(bufL, 0f)
        Arrays.fill(bufR, 0f)

        // 跨块续写仍在发声的音符（循环回卷不打断余音）；swap-remove 免去每次移除的整组搬移
        var voiceIndex = 0
        while (voiceIndex < voices.size) {
            val voice = voices[voiceIndex]
            renderVoice(voice, 0)
            if (voice.srcIdx >= voice.pcm.size - 1) {
                voices[voiceIndex] = voices[voices.size - 1]
                voices.removeAt(voices.size - 1)
            } else {
                voiceIndex++
            }
        }

        // 分段调度本块内新触发的音符；segment 边界即循环回卷点或曲尾
        var segStart = songFrame
        var outOffset = 0
        var remaining = SongTimeline.BLOCK_FRAMES
        while (remaining > 0 && mixState == MixState.PLAYING) {
            if (segStart >= tl.endFrame) {
                if (loopEnabled && tl.endFrame > tl.loopStartFrame &&
                    (tl.maxLoopCount == 0 || loopsLeft > 0)
                ) {
                    if (tl.maxLoopCount > 0) loopsLeft--
                    segStart = tl.loopStartFrame
                } else {
                    mixState = MixState.RING_OUT
                    ringEndFrame = tl.endFrame + SongTimeline.TAIL_FRAMES
                    break
                }
            }
            val segLen = min(remaining.toLong(), tl.endFrame - segStart).toInt()
            triggerEvents(tl, segStart, segStart + segLen, outOffset - segStart)
            segStart += segLen
            outOffset += segLen
            remaining -= segLen
        }
        songFrame = if (mixState == MixState.RING_OUT) segStart + remaining else segStart
        if (voices.isNotEmpty()) lastVoiceActiveFrame = songFrame

        // 母线效果在限幅量化前对 float 总线原位处理，限幅器继续兜底湿声抬升的能量
        effectChain.process(bufL, bufR, SongTimeline.BLOCK_FRAMES)
        mixToShorts(out)
    }

    /**
     * 混音线程在每次阻塞写后回填实际写入帧数
     *
     * 连续 [writeFaultLimit] 次零进展判定设备故障，进入 [MixState.FAULT]
     * （对外 [NbsPlayState.ERROR]）并停止调度
     */
    fun onBlockWritten(written: Int) {
        writtenFrames += written
        outputFrames += written
        if (written > 0) {
            zeroProgressBlocks = 0
            blockWrittenFrames += written
            if (blockWrittenFrames == SongTimeline.BLOCK_FRAMES) {
                blockWrittenFrames = 0
                finishRenderedBlock()
            }
            return
        }
        if (!isPlaying) return
        zeroProgressBlocks++
        if (zeroProgressBlocks < writeFaultLimit) return
        zeroProgressBlocks = 0
        mixState = MixState.FAULT
        errorMessage = WRITE_FAULT_MESSAGE
        emitState()
    }

    /** 整块 PCM 均已接受后确认曲尾，避免部分写入时提前发布自然结束。 */
    private fun finishRenderedBlock() {
        if (mixState != MixState.RING_OUT || songFrame < ringEndFrame || voices.isNotEmpty()) return
        val effectTailDone = songFrame >= lastVoiceActiveFrame + MAX_EFFECT_TAIL_FRAMES ||
            !effectChain.hasAudibleTail()
        if (!effectTailDone) return
        // 自然结束边沿以单调序号表达，避免 StateFlow 合流丢事件
        naturalEndSequence++
        mixState = MixState.FINISHED
    }

    /** 触发时间线 [rangeStart, rangeEnd) 内的全部音符；offsetBase 把谱面帧换算为块内偏移 */
    private fun triggerEvents(tl: SongTimeline, rangeStart: Long, rangeEnd: Long, offsetBase: Long) {
        if (tl.lengthTicks <= 0) return
        // 事件帧与 tick 网格在变速谱面中非线性，窗口与帧的换算可能错位一个 tick：
        // 两侧各扩 1 个 tick 兜底，精确帧区间检查保证不多触发
        val firstTick = (tl.tickOfFrame(rangeStart) - 1).coerceIn(0, tl.lengthTicks - 1)
        val lastTick = (tl.tickOfFrame(rangeEnd - 1) + 1)
            .coerceIn(firstTick, tl.lengthTicks - 1)
        for (tick in firstTick..lastTick) {
            val events = tl.eventsByTick.getOrNull(tick) ?: continue
            for (event in events) {
                if (event.frame in rangeStart..<rangeEnd) {
                    startVoice(event, (offsetBase + event.frame).toInt())
                }
            }
        }
    }

    /**
     * 触发新音符：立即在块内 [offset] 处起音，并加入活跃列表供后续块续写
     * @return 是否成功起音
     */
    private fun startVoice(event: NoteEvent, offset: Int): Boolean {
        if (offset >= SongTimeline.BLOCK_FRAMES) return false
        val sample = sampleCache.getOrNull(event.instrument) ?: return false
        // NBS 编辑器公式 0.5×2^((key+inst.key-78+pit/100)/12) 的等价形式：
        // 原版音色录制在高八度（key 45），sounded = key + inst.key - 45，速率 = 2^((sounded-45)/12)
        val semitones = event.key - 45 + event.semitoneOffset + event.pitchCents / 100.0
        val rate = (sample.sampleRate / SongTimeline.OUTPUT_RATE.toDouble()
            * 2.0.pow(semitones / 12.0)).toFloat()
        val voice = Voice(sample.pcm, rate, event.gainL, event.gainR)
        if (voices.size >= maxVoices) {
            // 超上限：偷用最接近播完的 voice 并就地复用槽位
            voices[mostProgressedVoiceIndex()] = voice
        } else {
            voices.add(voice)
        }
        triggeredNotes++
        renderVoice(voice, offset)
        return true
    }

    /** 最接近播完的 voice 下标（截尾音最不易察觉） */
    private fun mostProgressedVoiceIndex(): Int {
        var best = 0
        var bestProgress = -1f
        for (i in voices.indices) {
            val candidate = voices[i]
            val progress = candidate.srcIdx / candidate.pcm.size
            if (progress > bestProgress) {
                bestProgress = progress
                best = i
            }
        }
        return best
    }

    private fun renderVoice(voice: Voice, offset: Int) {
        if (offset >= SongTimeline.BLOCK_FRAMES) return
        val pcm = voice.pcm
        var out = offset.coerceAtLeast(0)
        val last = pcm.size - 1
        var src = voice.srcIdx
        val rate = voice.rate
        val gainL = voice.gainL
        val gainR = voice.gainR
        while (out < SongTimeline.BLOCK_FRAMES && src < last) {
            val i = src.toInt()
            val value = pcm[i] + (pcm[i + 1] - pcm[i]) * (src - i)
            bufL[out] += value * gainL
            bufR[out] += value * gainR
            src += rate
            out++
        }
        voice.srcIdx = src
    }

    /** 限幅 + 主音量 + 量化输出；逐样本快攻慢放，增益台阶只落在瞬态自身处而非块边界 */
    private fun mixToShorts(out: ShortArray) {
        var gain = limiterGain
        var idx = 0
        for (i in 0 until SongTimeline.BLOCK_FRAMES) {
            val l = bufL[i]
            val r = bufR[i]
            val absMax = max(abs(l), abs(r))
            gain = if (absMax * gain > 1f) 1f / absMax else min(1f, gain + LIMITER_RELEASE_PER_SAMPLE)
            val g = gain * smoothedVolume.next()
            out[idx++] = ((l * g).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            out[idx++] = ((r * g).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        limiterGain = gain
    }

    /** 刷新对外状态（命令处理与每块渲染后调用） */
    fun emitState() {
        val tl = timeline
        if (tl == null) {
            onState(NbsPlaybackState())
            return
        }
        // 对外进度 = 调度游标减去已写入但未消费的缓冲量
        val buffered = (writtenFrames - consumedFrames).coerceAtLeast(0L)
        val uiFrame = (songFrame - buffered).coerceIn(0L, tl.endFrame)
        val tick = tl.tickOfFrame(uiFrame)
        val playState = when (mixState) {
            MixState.IDLE -> NbsPlayState.IDLE
            MixState.PLAYING, MixState.RING_OUT -> NbsPlayState.PLAYING
            MixState.PAUSED -> NbsPlayState.PAUSED
            MixState.FAULT -> NbsPlayState.ERROR
            else -> NbsPlayState.STOPPED
        }
        val loopRemaining = when {
            !loopEnabled -> null
            tl.maxLoopCount == 0 -> 0 // 无限循环
            else -> loopsLeft
        }
        onState(
            NbsPlaybackState(
                playState = playState,
                naturalEnded = mixState == MixState.FINISHED,
                naturalEndSequence = naturalEndSequence,
                totalTicks = tl.lengthTicks,
                currentTick = tick,
                playedFrames = uiFrame,
                loopEnabled = loopEnabled,
                loopRemaining = loopRemaining,
                decodedSamples = decodedSamples,
                totalSamples = totalSamples,
                error = errorMessage
            )
        )
    }

    companion object {
        /** 同时发声上限；超限仅防极端谱面压垮 CPU */
        const val DEFAULT_MAX_VOICES = 1024

        /** 效果尾音最长保留 10s，避免极高反馈让播放器无法自然结束 */
        const val MAX_EFFECT_TAIL_FRAMES = SongTimeline.OUTPUT_RATE * 10L

        /** 限幅器释放速度：每块（50ms）恢复 0.05，满恢复约 1s；逐样本折算避免块间增益台阶 */
        const val LIMITER_RELEASE_PER_BLOCK = 0.05f

        /** 逐样本限幅的恢复步进（= 每块恢复量 / 块帧数） */
        const val LIMITER_RELEASE_PER_SAMPLE = LIMITER_RELEASE_PER_BLOCK / SongTimeline.BLOCK_FRAMES

        /** 设备写入零进展判定阈值：连续 3 次无进展即进入 ERROR */
        const val WRITE_FAULT_LIMIT = 3
    }
}
