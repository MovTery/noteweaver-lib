// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.audio.effects.MasterEffectsConfig
import com.movtery.noteweaver.format.NbsSong
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.flow.StateFlow

/**
 * NBS 单曲播放控制面
 */
interface NbsPlayer {
    /**
     * 播放状态流
     */
    val state: StateFlow<NbsPlaybackState>

    /**
     * 挂起装载谱面并解码音源，返回构建好的 [SongTimeline]
     * @param autoPlay 装载完成后是否立即播放
     */
    suspend fun load(
        song: NbsSong,
        sounds: SoundResolution,
        autoPlay: Boolean = false
    ): SongTimeline

    /** 开始播放；在自然结束后调用等价于从头重播。 */
    fun play()

    /** 暂停播放，保留进度。 */
    fun pause()

    /** 跳转到指定 NBS tick；播放与暂停状态下均有效。 */
    fun seekTick(tick: Int)

    /**
     * 启用/禁用谱面声明的曲内循环。
     */
    fun setLoopEnabled(enabled: Boolean)

    /** 设置主输出音量（0-1）。 */
    fun setVolume(volume: Float)

    /** 整体替换母线效果台配置；混音线程在块边界换用，不中断当前块。 */
    fun setEffects(config: MasterEffectsConfig)

    /** 终态释放混音线程与设备；之后所有调用必须是安全的空操作。 */
    fun release()
}
