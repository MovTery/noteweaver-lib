// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio.effects

/** 低通/高通滤波参数 */
data class FilterConfig(
    val enabled: Boolean = false,
    /** 低通截止频率 Hz，默认接近直通 */
    val lowpassHz: Float = 20_000f,
    /** 高通截止频率 Hz，默认接近直通 */
    val highpassHz: Float = 20f,
)

/** 回声/延迟参数 */
data class EchoConfig(
    val enabled: Boolean = false,
    /** 延迟时长，自由毫秒 */
    val delayMs: Float = 250f,
    /** 反馈量 0~0.9，决定回声重复次数 */
    val feedback: Float = 0.2f,
    /** 湿声比例 0~1，干声始终直通 */
    val wet: Float = 0.15f,
)

/** Freeverb 混响参数 */
data class ReverbConfig(
    val enabled: Boolean = false,
    /** 房间大小 0~1，对应梳状反馈深度 */
    val roomSize: Float = 0.8f,
    /** 阻尼 0~1，越大高频衰减越快 */
    val damping: Float = 0.15f,
    /** 湿声比例 0~1，干声始终直通 */
    val wet: Float = 0.1f,
)

/**
 * 母线效果台配置快照
 * @param filter 滤波效果
 * @param echo 回声效果
 * @param reverb 混响效果
 */
data class MasterEffectsConfig(
    val filter: FilterConfig = FilterConfig(),
    val echo: EchoConfig = EchoConfig(),
    val reverb: ReverbConfig = ReverbConfig(),
)
