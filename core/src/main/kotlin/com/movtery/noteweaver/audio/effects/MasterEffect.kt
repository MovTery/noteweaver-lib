// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio.effects

/** 母线效果 */
interface MasterEffect {
    /** 原位处理 [frames] 帧，处理后缓冲内容即为本效果的输出 */
    fun process(bufL: FloatArray, bufR: FloatArray, frames: Int)

    /** 清空延迟状态；装载或 seek 后旧位置的音频内容作废 */
    fun reset()

    /** 是否仍有可闻延迟输出；仅曲尾阶段查询，使用阈值避开 denormal 抗噪偏移 */
    fun hasAudibleTail(): Boolean
}

internal const val EFFECT_TAIL_THRESHOLD = 1e-4f
private const val PARAMETER_SMOOTHING_FRAMES = 480 // 10ms @48kHz

/** 块边界设置目标值，音频帧内线性趋近；首次配置可直接吸附避免不必要的开播淡入 */
internal class SmoothedFloat(initial: Float) {
    var value = initial
        private set
    var target = initial
        private set
    private var step = 0f

    fun setTarget(newTarget: Float, immediate: Boolean) {
        target = newTarget
        if (immediate) {
            value = newTarget
            step = 0f
        } else {
            step = (newTarget - value) / PARAMETER_SMOOTHING_FRAMES
        }
    }

    fun next(): Float {
        if (value == target) return value
        value = if (step > 0f) minOf(target, value + step) else maxOf(target, value + step)
        return value
    }

    fun snap() {
        value = target
        step = 0f
    }
}
