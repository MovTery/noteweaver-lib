// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.audio.effects.MasterEffectsConfig


/**
 * 提交给混音线程的播放控制命令，由混音线程单点消费。
 *
 * 这是 [NbsPlayerEngine] 与混音线程之间的内部协议；
 * 公开仅为平台实现与测试需要，调用方应通过 [NbsPlayer] 面板操作，
 * 不直接构造命令。
 */
sealed interface PlayerCommand

/**
 * 装载谱面
 * @param timeline 被装载的谱面的时间线
 * @param samples 被装载的谱面的音源表
 * @param autoPlay 装在完成后是否立即播放
 */
class LoadCommand(
    val timeline: SongTimeline,
    val samples: Map<Int, DecodedSample?>,
    val autoPlay: Boolean = false,
) : PlayerCommand

/** 播放命令 */
data object PlayCommand : PlayerCommand

/** 暂停命令 */
data object PauseCommand : PlayerCommand

/** 跳转到指定 tick */
class SeekCommand(val tick: Int) : PlayerCommand

/** 是否启用谱面声明的曲内循环 */
class SetLoopEnabledCommand(val enabled: Boolean) : PlayerCommand

/** 调整主音量（0-1） */
class VolumeCommand(val volume: Float) : PlayerCommand

/** 整体替换母线效果台配置，混音线程在块边界换用 */
class SetEffectsCommand(val config: MasterEffectsConfig) : PlayerCommand

/** 释放 */
data object ReleaseCommand : PlayerCommand