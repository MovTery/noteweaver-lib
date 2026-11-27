// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package com.movtery.noteweaver.controller

import com.movtery.noteweaver.NoteWeaverPlaybackMode
import com.movtery.noteweaver.audio.NbsPlayState
import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.atomics.AtomicInt
import kotlin.random.Random

/** 队列协调器状态 */
data class NbsPlaybackCoordinatorState(
    /** 当前队列播放模式。 */
    val playbackMode: NoteWeaverPlaybackMode = NoteWeaverPlaybackMode.SEQUENTIAL,
    /** 用户或自动续播是否仍有播放意图；装载期间暂停会清除它。 */
    val playRequested: Boolean = false
)

/**
 * 队列协调器
 */
class NbsPlaybackCoordinator(
    private val controller: NbsPlayerController,
    parentScope: CoroutineScope,
    initialMode: NoteWeaverPlaybackMode = NoteWeaverPlaybackMode.SEQUENTIAL,
    private val random: Random = Random.Default
) {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job)

    /** 串行化所有队列命令与装载回调；协调器内部状态只在锁内变更。 */
    private val commandMutex = Mutex()
    private val disposed = AtomicInt(0)

    private val _state = MutableStateFlow(NbsPlaybackCoordinatorState(playbackMode = initialMode))
    val state: StateFlow<NbsPlaybackCoordinatorState> = _state.asStateFlow()

    // SHUFFLE 会话：bag 是待播池，history 支持上一首回退，
    // playedPaths 防止一轮内重复，historyIndex 是回退/前进游标
    private val shuffleBag = mutableListOf<NbsLibraryEntry>()
    private val shuffleHistory = mutableListOf<NbsLibraryEntry>()
    private val shufflePlayedPaths = mutableSetOf<String>()
    private var shuffleHistoryIndex = -1

    private data class ShuffleTarget(
        val entry: NbsLibraryEntry,
        val fromHistory: Boolean
    )

    init {
        controller.setLoopEnabled(initialMode == NoteWeaverPlaybackMode.SONG_LOOP)
        if (initialMode == NoteWeaverPlaybackMode.SHUFFLE) resetShuffleSession()
        // 曲库变化时维护 shuffle 待播池：移除失效/已播条目，新条目随机插入
        scope.launch {
            controller.state
                .map { it.library }
                .distinctUntilChanged()
                .collect { entries -> launchCommand { reconcileShuffleBag(entries) } }
        }
        // 自然结束按序号检测：即使 PLAYING 帧被 StateFlow 合流掉也不会漏事件
        scope.launch {
            var previousNaturalEnd = controller.playback.value.naturalEndSequence
            controller.playback.collect { current ->
                val completed = current.naturalEndSequence > previousNaturalEnd
                previousNaturalEnd = current.naturalEndSequence
                if (completed) {
                    launchCommand {
                        if (controller.state.value.loadingFile == null && _state.value.playRequested) {
                            onNaturalFinished()
                        }
                    }
                }
            }
        }
    }

    /** 转发曲库刷新。 */
    fun refreshLibrary() = controller.refreshLibrary()

    /** 转发错误清除。 */
    fun clearError() = controller.clearError()

    /**
     * 播放/暂停切换；未选曲时从曲库第一首开始。
     * 判断以 [NbsPlaybackCoordinatorState.playRequested] 优先：PlayCommand 已提交
     * 但 PLAYING 尚未发布的窗口内调用也正确执行暂停。
     */
    fun playPause() = launchCommand {
        // play() 只提交异步命令；状态尚未变为 PLAYING 时也必须按播放意图执行暂停。
        if (_state.value.playRequested || controller.playback.value.playState == NbsPlayState.PLAYING) {
            pauseInternal()
            return@launchCommand
        }
        if (controller.state.value.selectedEntry == null) {
            controller.state.value.library.firstOrNull()?.let(::selectSongInternal)
            return@launchCommand
        }
        playInternal()
    }

    /** 播放当前曲；未选曲时从曲库第一首开始。 */
    fun play() = launchCommand { playInternal() }

    /** 暂停并清除播放意图；装载中的 autoPlay 请求也会被拦下。 */
    fun pause() = launchCommand { pauseInternal() }

    /** 从头重播当前曲；无选曲时空操作。 */
    fun replay() = launchCommand {
        if (controller.state.value.selectedEntry == null) return@launchCommand
        _state.value = _state.value.copy(playRequested = true)
        controller.replay()
    }

    /** 选择并播放歌曲；重复选择当前锚点曲目为空操作。 */
    fun selectSong(entry: NbsLibraryEntry) = launchCommand {
        selectSongInternal(entry)
    }

    /**
     * 上一首：SHUFFLE 沿 history 回退（跳过失效条目），其他模式按曲库顺序回卷。
     * 手动上下曲总是换曲，不区分自然结束。
     */
    fun previousSong() = launchCommand {
        val entries = controller.state.value.library
        if (entries.isEmpty()) return@launchCommand
        if (_state.value.playbackMode == NoteWeaverPlaybackMode.SHUFFLE) {
            while (shuffleHistoryIndex > 0) {
                val target = shuffleHistory[--shuffleHistoryIndex]
                if (target.isValid()) {
                    loadTarget(target, automatic = false)
                    return@launchCommand
                }
            }
            return@launchCommand
        }
        val currentIndex = entries.indexOfFirst {
            it.path() == selectionAnchorPath()
        }
        val target = if (currentIndex < 0) {
            entries.last()
        } else {
            entries[(currentIndex - 1 + entries.size) % entries.size]
        }
        loadTarget(target, automatic = false)
    }

    /** 下一首：SHUFFLE 从会话取目标，其他模式顺序前进并回卷（手动操作总是可回卷）。 */
    fun nextSong() = launchCommand {
        if (controller.state.value.library.isEmpty()) return@launchCommand
        when (_state.value.playbackMode) {
            NoteWeaverPlaybackMode.SHUFFLE -> {
                nextShuffleTarget()?.let { target ->
                    loadTarget(target.entry, automatic = false)
                }
            }
            else -> {
                sequentialTarget(
                    wrap = true,
                    anchorPath = selectionAnchorPath()
                )?.let { loadTarget(it, automatic = false) }
            }
        }
    }

    /** 循环切换播放模式。 */
    fun cyclePlaybackMode() = launchCommand {
        setPlaybackModeInternal(_state.value.playbackMode.next())
    }

    /** 设置播放模式；SONG_LOOP 同步曲内循环开关，进出 SHUFFLE 重置/清空会话。 */
    fun setPlaybackMode(mode: NoteWeaverPlaybackMode) = launchCommand {
        setPlaybackModeInternal(mode)
    }

    /** 转发音量设置。 */
    fun setVolume(volume: Float) = launchCommand {
        controller.setVolume(volume)
    }

    /** 转发母线效果配置。 */
    fun setEffects(config: MasterEffectsConfig) = launchCommand {
        controller.setEffects(config)
    }

    /** 定位后播放；无选曲时空操作。 */
    fun seekTick(tick: Int) = launchCommand {
        if (controller.state.value.selectedEntry == null) return@launchCommand
        _state.value = _state.value.copy(playRequested = true)
        controller.seekTick(tick)
    }

    /** 停止自然结束监听与队列命令，不释放控制器或播放器。 */
    fun dispose() {
        if (!disposed.compareAndSet(0, 1)) return
        job.cancel()
        _state.value = _state.value.copy(playRequested = false)
    }

    /** 命令队列入口；dispose 后丢弃命令，执行前再查一次避免排队期间 dispose。 */
    private fun launchCommand(command: () -> Unit) {
        if (disposed.load() == 1) return
        scope.launch {
            commandMutex.withLock {
                if (disposed.load() == 0) command()
            }
        }
    }

    private fun playInternal() {
        val selected = controller.state.value.selectedEntry
        if (selected == null) {
            controller.state.value.library.firstOrNull()?.let(::selectSongInternal)
            return
        }
        _state.value = _state.value.copy(playRequested = true)
        controller.play()
    }

    private fun pauseInternal() {
        _state.value = _state.value.copy(playRequested = false)
        controller.pause()
    }

    /** 手动选曲：SHUFFLE 下把目标记入 history 并从 bag 移除；重复选择锚点曲目为空操作。 */
    private fun selectSongInternal(entry: NbsLibraryEntry) {
        if (selectionAnchorPath() == entry.file.toString()) return
        if (_state.value.playbackMode == NoteWeaverPlaybackMode.SHUFFLE) {
            trimShuffleForward()
            shuffleHistory += entry
            shuffleHistoryIndex = shuffleHistory.lastIndex
            shufflePlayedPaths += entry.path()
            shuffleBag.removeAll { it.path() == entry.path() }
        }
        loadTarget(entry, automatic = false)
    }

    private fun setPlaybackModeInternal(mode: NoteWeaverPlaybackMode) {
        _state.value = _state.value.copy(playbackMode = mode)
        controller.setLoopEnabled(mode == NoteWeaverPlaybackMode.SONG_LOOP)
        if (mode == NoteWeaverPlaybackMode.SHUFFLE) {
            resetShuffleSession()
        } else {
            clearShuffleSession()
        }
    }

    /** 自然结束续播分发；SONG_LOOP 曲目若无有效曲内循环会自然结束，不制造续播意图。 */
    private fun onNaturalFinished() {
        when (_state.value.playbackMode) {
            NoteWeaverPlaybackMode.SEQUENTIAL,
            NoteWeaverPlaybackMode.SHUFFLE -> advanceAutomatically()
            NoteWeaverPlaybackMode.REPEAT_ONE -> controller.replay()
            NoteWeaverPlaybackMode.SONG_LOOP -> {
                // 未声明有效曲内循环的谱面仍会自然结束，此时不制造续播意图。
                _state.value = _state.value.copy(playRequested = false)
            }
        }
    }

    /**
     * 自动推进到下一首；装载失败时以失败曲目为锚点重试，
     * 重试次数上限即曲库大小，耗尽后清除播放意图。
     * SHUFFLE 只在首轮允许 refill，失败重试不再引入重复候选。
     */
    private fun advanceAutomatically(
        attempt: Int = 0,
        anchorPath: String? = controller.state.value.selectedFile?.toString()
    ) {
        when (_state.value.playbackMode) {
            NoteWeaverPlaybackMode.SEQUENTIAL -> {
                val target = sequentialTarget(wrap = false, anchorPath = anchorPath)
                if (target == null) {
                    _state.value = _state.value.copy(playRequested = false)
                } else {
                    loadTarget(target, automatic = true, attempt = attempt)
                }
            }
            NoteWeaverPlaybackMode.SHUFFLE -> {
                val target = nextShuffleTarget(allowRefill = attempt == 0)
                if (target == null) {
                    _state.value = _state.value.copy(playRequested = false)
                } else {
                    loadTarget(target.entry, automatic = true, attempt = attempt)
                }
            }
            NoteWeaverPlaybackMode.REPEAT_ONE -> if (attempt == 0) controller.replay()
            NoteWeaverPlaybackMode.SONG_LOOP -> _state.value = _state.value.copy(playRequested = false)
        }
    }

    /** 顺序模式目标：锚点不存在时从第一首开始；wrap=false 到列表末尾即停止。 */
    private fun sequentialTarget(wrap: Boolean, anchorPath: String?): NbsLibraryEntry? {
        val entries = controller.state.value.library
        if (entries.isEmpty()) return null
        val anchorIndex = entries.indexOfFirst { it.path() == anchorPath }
        if (anchorIndex < 0) return entries.first()
        val nextIndex = anchorIndex + 1
        return when {
            nextIndex < entries.size -> entries[nextIndex]
            wrap -> entries.first()
            else -> null
        }
    }

    /**
     * 发起装载（autoPlay=false）；成功回调确认播放意图后才真正 play。
     * 自动装载失败按 [advanceAutomatically] 有限重试；手动失败回读播放器实际状态。
     */
    private fun loadTarget(entry: NbsLibraryEntry, automatic: Boolean, attempt: Int = 0) {
        _state.value = _state.value.copy(playRequested = true)
        controller.selectSong(
            entry = entry,
            loopEnabled = _state.value.playbackMode == NoteWeaverPlaybackMode.SONG_LOOP,
            onResult = { success ->
                scope.launch {
                    commandMutex.withLock {
                        if (disposed.load() == 1) return@withLock
                        if (success) {
                            controller.setLoopEnabled(
                                _state.value.playbackMode == NoteWeaverPlaybackMode.SONG_LOOP
                            )
                            // 装载期间切入 SHUFFLE 的曲目在此补记会话，
                            // 否则它仍是待播池成员，曲尾立即重复抽到
                            if (_state.value.playbackMode == NoteWeaverPlaybackMode.SHUFFLE &&
                                entry.path() !in shufflePlayedPaths
                            ) {
                                trimShuffleForward()
                                shuffleHistory += entry
                                shuffleHistoryIndex = shuffleHistory.lastIndex
                                shufflePlayedPaths += entry.path()
                                shuffleBag.removeAll { it.path() == entry.path() }
                            }
                            if (_state.value.playRequested) controller.play()
                        } else if (automatic) {
                            if (!_state.value.playRequested) return@withLock
                            val maxAttempts = controller.state.value.library.size
                            if (attempt + 1 < maxAttempts) {
                                advanceAutomatically(attempt + 1, entry.path())
                            } else {
                                _state.value = _state.value.copy(playRequested = false)
                            }
                        } else {
                            _state.value = _state.value.copy(
                                playRequested = controller.playback.value.playState == NbsPlayState.PLAYING
                            )
                        }
                    }
                }
            }
        )
    }

    /** 重建 shuffle 会话：当前选曲作为 history 起点，其余曲目洗牌入 bag。 */
    private fun resetShuffleSession() {
        clearShuffleSession()
        controller.state.value.selectedEntry?.let { current ->
            shuffleHistory += current
            shuffleHistoryIndex = 0
            shufflePlayedPaths += current.path()
        }
        shuffleBag += controller.state.value.library
            .filterNot { it.path() in shufflePlayedPaths }
            .shuffled(random)
    }

    private fun clearShuffleSession() {
        shuffleBag.clear()
        shuffleHistory.clear()
        shufflePlayedPaths.clear()
        shuffleHistoryIndex = -1
    }

    /** 曲库变化时同步 bag：同路径刷新替换为新实例，移除失效/已播条目，新条目随机位置插入。 */
    private fun reconcileShuffleBag(entries: List<NbsLibraryEntry>) {
        if (_state.value.playbackMode != NoteWeaverPlaybackMode.SHUFFLE) return
        val byPath = entries.associateBy { it.path() }
        // 同路径谱面刷新：以曲库新实例替换会话中的旧快照，避免继续装载旧 song
        for (index in shuffleBag.indices) shuffleBag[index] = byPath[shuffleBag[index].path()] ?: shuffleBag[index]
        for (index in shuffleHistory.indices) {
            byPath[shuffleHistory[index].path()]?.let { shuffleHistory[index] = it }
        }
        val validPaths = entries.mapTo(mutableSetOf()) { it.path() }
        shuffleBag.removeAll { it.path() !in validPaths || it.path() in shufflePlayedPaths }
        val pendingPaths = shuffleBag.mapTo(mutableSetOf()) { it.path() }
        entries.forEach { entry ->
            if (entry.path() !in shufflePlayedPaths && entry.path() !in pendingPaths) {
                shuffleBag.add(random.nextInt(shuffleBag.size + 1), entry)
                pendingPaths += entry.path()
            }
        }
    }

    /**
     * 取下一个 shuffle 目标：先走 history 前进游标，再从 bag 出队。
     * [allowRefill] 控制耗尽时是否重开一轮（自动续播失败重试时为 false，
     * 防止 refill 把已失败候选重新洗回来）。
     */
    private fun nextShuffleTarget(allowRefill: Boolean = true): ShuffleTarget? {
        while (shuffleHistoryIndex < shuffleHistory.lastIndex) {
            val target = shuffleHistory[++shuffleHistoryIndex]
            if (target.isValid()) return ShuffleTarget(target, fromHistory = true)
        }
        if (shuffleBag.isEmpty() && allowRefill) refillShuffleBag()
        while (shuffleBag.isNotEmpty()) {
            val target = shuffleBag.removeAt(0)
            if (!target.isValid()) continue
            trimShuffleForward()
            shuffleHistory += target
            shuffleHistoryIndex = shuffleHistory.lastIndex
            shufflePlayedPaths += target.path()
            return ShuffleTarget(target, fromHistory = false)
        }
        return null
    }

    /** 一轮播完：清空已播记录重开一轮，只保留当前曲不立即重复。 */
    private fun refillShuffleBag() {
        val currentPath = controller.state.value.selectedFile?.toString()
        shufflePlayedPaths.clear()
        currentPath?.let(shufflePlayedPaths::add)
        var candidates = controller.state.value.library.filterNot { it.path() == currentPath }
        if (candidates.isEmpty() && controller.state.value.library.size == 1) {
            candidates = controller.state.value.library
        }
        shuffleBag += candidates.shuffled(random)
    }

    /** 回退后前进：丢弃 history 游标之后的分支。 */
    private fun trimShuffleForward() {
        if (shuffleHistoryIndex >= 0 && shuffleHistoryIndex < shuffleHistory.lastIndex) {
            shuffleHistory.subList(shuffleHistoryIndex + 1, shuffleHistory.size).clear()
        }
    }

    /** 上下曲与重复选曲的锚点：装载中的 pending 选曲优先于已选中曲目。 */
    private fun selectionAnchorPath(): String? {
        val state = controller.state.value
        return state.loadingFile?.toString() ?: state.selectedFile?.toString()
    }

    private fun NbsLibraryEntry.path(): String = file.toString()

    /** 条目是否仍在当前曲库中（按路径判断）。 */
    private fun NbsLibraryEntry.isValid(): Boolean =
        controller.state.value.library.any { it.path() == path() }
}
