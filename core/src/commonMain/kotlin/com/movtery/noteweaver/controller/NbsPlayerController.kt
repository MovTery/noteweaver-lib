// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package com.movtery.noteweaver.controller

import com.movtery.noteweaver.audio.NbsPlaybackState
import com.movtery.noteweaver.audio.NbsPlayer
import com.movtery.noteweaver.audio.SongTimeline
import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.sound.NbsSoundProvider
import com.movtery.noteweaver.sound.SoundRequest
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Path
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt

private const val TAG = "NbsController"

/** 播放器可恢复错误 */
sealed interface NbsPlayerError {
    /**
     * 单个谱面解析失败。
     * 库内扫描器对无效谱面只记录日志并跳过，不产生此错误；
     * 接入端自行扫描谱面时可以使用。
     */
    data class ParseFailed(val fileName: String, val reason: String) : NbsPlayerError

    /** 曲库目录刷新失败（目录不可用或扫描 IO 出错）；曲库保持上次结果。 */
    data class RefreshFailed(val directory: Path, val reason: String) : NbsPlayerError

    /** 选曲装载失败（音源解析或谱面装载抛错）；当前选曲状态不变。 */
    data class LoadFailed(val fileName: String, val reason: String) : NbsPlayerError
}

/** 曲库与当前单曲的不可变状态，不包含队列播放模式（那是协调器的职责）。 */
data class NbsControllerState(
    /** 扫描到的曲库条目，按扫描顺序（即默认顺序播放顺序）。 */
    val library: List<NbsLibraryEntry> = emptyList(),
    /** 是否有进行中的曲库刷新。 */
    val isRefreshing: Boolean = false,
    /** 最近一次装载成功的条目。 */
    val selectedEntry: NbsLibraryEntry? = null,
    /** 装载中的文件；也是上下曲操作的 pending 选曲锚点（见协调器）。 */
    val loadingFile: Path? = null,
    /** 当前谱面的音源解析结果。 */
    val soundResolution: SoundResolution? = null,
    /** 当前谱面的播放时间线。 */
    val timeline: SongTimeline? = null,
    /** 最近的播放器错误；由 [NbsPlayerController.clearError] 清除。 */
    val error: NbsPlayerError? = null,
    /** 主音量（0-1），本控制器最近一次提交的值。 */
    val volume: Float = 1f,
    /** 母线效果配置，本控制器最近一次提交的值。 */
    val effects: MasterEffectsConfig = MasterEffectsConfig()
) {
    /** 当前选中的谱面（[selectedEntry] 的便捷读取）。 */
    val selectedSong get() = selectedEntry?.song

    /** 当前选中曲目文件（[selectedEntry] 的便捷读取）。 */
    val selectedFile get() = selectedEntry?.file
}

/**
 * 曲库与单曲装载控制器
 */
class NbsPlayerController(
    private val player: NbsPlayer,
    private val soundProvider: NbsSoundProvider,
    val libraryDirectory: Path,
    parentScope: CoroutineScope,
    libraryScanner: NbsLibraryScanner = NbsDirectoryLibraryScanner(libraryDirectory),
    private val ioDispatcher: CoroutineDispatcher = platformIODispatcher,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job)

    private val _state = MutableStateFlow(NbsControllerState())
    val state: StateFlow<NbsControllerState> = _state.asStateFlow()

    /** 播放器状态转发；播放进度等以播放器为准，不进入 [state]。 */
    val playback: StateFlow<NbsPlaybackState> get() = player.state

    // 选曲代际与串行装载锁，防止慢速完成的旧选曲在新选曲之后提交
    private val loadGeneration = AtomicInt(0)
    private val refreshGeneration = AtomicInt(0)
    private val loadMutex = Mutex()

    /** 序列化状态提交；跨平台监视器锁的等价物 */
    private val stateMutex = Mutex()
    private val disposed = AtomicInt(0)

    @Volatile
    private var activeLoad: Job? = null

    @Volatile
    private var activeRefresh: Job? = null

    @Volatile
    private var libraryScanner0: NbsLibraryScanner = libraryScanner

    /**
     * 启动一次曲库刷新；新刷新会取消尚未完成的旧刷新。
     * 失败时设置 [NbsPlayerError.RefreshFailed]，曲库保持上次结果。
     */
    fun refreshLibrary() {
        if (disposed.load() == 1) return
        val generation = refreshGeneration.fetchAndAdd(1) + 1
        activeRefresh?.cancel()
        _state.value = _state.value.copy(isRefreshing = true)
        val refresh = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val entries = withContext(ioDispatcher) {
                    libraryScanner0.scan()
                }
                stateMutex.withLock {
                    if (generation == refreshGeneration.load() && disposed.load() == 0) {
                        _state.value = _state.value.copy(library = entries, error = null)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warning(TAG, "library refresh failed: ${e.message}")
                stateMutex.withLock {
                    if (generation == refreshGeneration.load() && disposed.load() == 0) {
                        _state.value = _state.value.copy(
                            error = NbsPlayerError.RefreshFailed(libraryDirectory, e.message.orEmpty())
                        )
                    }
                }
            } finally {
                stateMutex.withLock {
                    if (generation == refreshGeneration.load()) {
                        _state.value = _state.value.copy(isRefreshing = false)
                    }
                }
            }
        }
        activeRefresh = refresh
        refresh.start()
    }

    /**
     * 以宿主给定的文件路径列表替换曲库来源并启动刷新。
     */
    fun refreshLibraryWith(paths: List<Path>) {
        if (disposed.load() == 1) return
        libraryScanner0 = NbsPathListLibraryScanner(paths, logger)
        refreshLibrary()
    }

    /**
     * 选择并装载曲目，不自动播放。
     *
     * 新选曲会取消旧选曲；只有仍是最新代际的请求才更新状态并调用 [onResult]。
     * 被更新请求取代或已 dispose 的装载不会回调 [onResult]——
     * 调用方不能用“回调必然到达”做状态机假设。
     *
     * @param loopEnabled 装载成功后应用到播放器的曲内循环开关
     * @param onResult 最新代际装载的成败回调（true=成功）；在装载协程上下文调用
     */
    fun selectSong(
        entry: NbsLibraryEntry,
        loopEnabled: Boolean = false,
        onResult: (Boolean) -> Unit = {}
    ) {
        if (disposed.load() == 1) {
            onResult(false)
            return
        }
        val generation = loadGeneration.fetchAndAdd(1) + 1
        activeLoad?.cancel()
        _state.value = _state.value.copy(loadingFile = entry.file)
        val load = scope.launch(start = CoroutineStart.LAZY) {
            val result = loadMutex.withLock {
                if (generation != loadGeneration.load()) return@withLock null
                try {
                    val sounds = withContext(ioDispatcher) {
                        soundProvider.resolve(SoundRequest.from(entry.song))
                    }
                    if (generation != loadGeneration.load()) return@withLock null
                    val timeline = withContext(ioDispatcher) {
                        player.load(entry.song, sounds, autoPlay = false)
                    }
                    currentCoroutineContext().ensureActive()
                    val committed = stateMutex.withLock commit@{
                        if (generation != loadGeneration.load() || disposed.load() == 1) {
                            return@commit false
                        }
                        player.setLoopEnabled(loopEnabled)
                        _state.value = _state.value.copy(
                            selectedEntry = entry,
                            loadingFile = null,
                            soundResolution = sounds,
                            timeline = timeline,
                            error = null
                        )
                        true
                    }
                    committed
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warning(TAG, "load failed: ${entry.file.name} (${e.message})")
                    stateMutex.withLock {
                        if (generation != loadGeneration.load() || disposed.load() == 1) {
                            return@withLock null
                        }
                        _state.value = _state.value.copy(
                            loadingFile = null,
                            error = NbsPlayerError.LoadFailed(entry.file.name, e.message.orEmpty())
                        )
                    }
                    false
                }
            }
            if (result != null) {
                stateMutex.withLock {
                    if (generation == loadGeneration.load() && disposed.load() == 0) {
                        onResult(result)
                    }
                }
            }
        }
        activeLoad = load
        load.start()
    }

    /** 转发播放命令；dispose 后为空操作。队列协调器应通过协调器 API 而不是直调这里。 */
    fun play() {
        if (disposed.load() == 0) player.play()
    }

    /** 转发暂停命令；dispose 后为空操作。 */
    fun pause() {
        if (disposed.load() == 0) player.pause()
    }

    /** 从头重播。 */
    fun replay() {
        if (disposed.load() == 1) return
        player.seekTick(0)
        player.play()
    }

    /** 定位后按面板约定继续播放。 */
    fun seekTick(tick: Int) {
        if (disposed.load() == 1) return
        player.seekTick(tick)
        player.play()
    }

    /** 设置曲内循环开关（对谱面声明了循环的曲目生效）。 */
    fun setLoopEnabled(enabled: Boolean) {
        if (disposed.load() == 0) player.setLoopEnabled(enabled)
    }

    /** 设置主音量（0-1，越界钳制）；先更新本地状态再提交播放器。 */
    fun setVolume(volume: Float) {
        if (disposed.load() == 1) return
        val clamped = volume.coerceIn(0f, 1f)
        _state.value = _state.value.copy(volume = clamped)
        player.setVolume(clamped)
    }

    /** 整体替换母线效果配置；先更新本地状态再提交播放器。 */
    fun setEffects(config: MasterEffectsConfig) {
        if (disposed.load() == 1) return
        _state.value = _state.value.copy(effects = config)
        player.setEffects(config)
    }

    /** 清除错误内容。 */
    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    /** 取消扫描与装载，不释放播放器。 */
    fun dispose() {
        if (!disposed.compareAndSet(0, 1)) return
        loadGeneration.fetchAndAdd(1) + 1
        refreshGeneration.fetchAndAdd(1) + 1
        activeLoad?.cancel()
        activeRefresh?.cancel()
        job.cancel()
        _state.value = _state.value.copy(isRefreshing = false, loadingFile = null)
    }
}
