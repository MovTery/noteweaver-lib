// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio.effects

import java.util.Arrays
import kotlin.math.abs
import kotlin.math.roundToInt

/** 反馈延迟回声 */
class EchoEffect(private val sampleRate: Int) : MasterEffect {
    private val bufferL = FloatArray(frameCount(MAX_DELAY_MS))
    private val bufferR = FloatArray(bufferL.size)
    private var writeIdx = 0
    private var delayFrames = -1
    private var previousDelayFrames = -1
    private val delayBlend = SmoothedFloat(1f)
    private val feedback = SmoothedFloat(0f)
    private val wet = SmoothedFloat(0f)
    private var initialized = false

    /** 延迟变化保留同一条历史，并在旧、新读取位置之间交叉淡化 */
    fun apply(config: EchoConfig) {
        val immediate = !initialized
        val frames = frameCount(config.delayMs.coerceIn(MIN_DELAY_MS, MAX_DELAY_MS))
        if (delayFrames < 0) {
            delayFrames = frames
            previousDelayFrames = frames
            delayBlend.setTarget(1f, true)
        } else if (frames != delayFrames) {
            previousDelayFrames = delayFrames
            delayFrames = frames
            delayBlend.setTarget(0f, true)
            delayBlend.setTarget(1f, immediate)
        }
        feedback.setTarget(config.feedback.coerceIn(0f, MAX_FEEDBACK), immediate)
        wet.setTarget(if (config.enabled) config.wet.coerceIn(0f, 1f) else 0f, immediate)
    }

    override fun process(bufL: FloatArray, bufR: FloatArray, frames: Int) {
        initialized = true
        if (wet.value == 0f && wet.target == 0f) return
        val bufferL = this.bufferL
        val bufferR = this.bufferR
        val size = bufferL.size
        var write = writeIdx
        var readOld = (write - previousDelayFrames + size) % size
        var readNew = (write - delayFrames + size) % size
        for (i in 0 until frames) {
            val dryL = bufL[i]
            val dryR = bufR[i]
            val blend = delayBlend.next()
            val delayedL = bufferL[readOld] * (1f - blend) + bufferL[readNew] * blend
            val delayedR = bufferR[readOld] * (1f - blend) + bufferR[readNew] * blend
            val feedbackNow = feedback.next()
            val wetNow = wet.next()
            // 微小直流偏移让衰减尾远离 denormal 区间，防止 ARM 端性能塌陷
            bufferL[write] = dryL + delayedL * feedbackNow + DENOISE_OFFSET
            bufferR[write] = dryR + delayedR * feedbackNow + DENOISE_OFFSET
            bufL[i] = dryL + delayedL * wetNow
            bufR[i] = dryR + delayedR * wetNow
            if (++write == size) write = 0
            if (++readOld == size) readOld = 0
            if (++readNew == size) readNew = 0
        }
        writeIdx = write
        if (wet.value == 0f && wet.target == 0f) clearDelayLine()
    }

    override fun reset() {
        clearDelayLine()
        feedback.snap()
        wet.snap()
        initialized = false
    }

    private fun clearDelayLine() {
        Arrays.fill(bufferL, 0f)
        Arrays.fill(bufferR, 0f)
        writeIdx = 0
        previousDelayFrames = delayFrames
        delayBlend.setTarget(1f, true)
    }

    override fun hasAudibleTail(): Boolean {
        if (wet.value <= 0f && wet.target <= 0f) return false
        for (value in bufferL) if (abs(value) > EFFECT_TAIL_THRESHOLD) return true
        for (value in bufferR) if (abs(value) > EFFECT_TAIL_THRESHOLD) return true
        return false
    }

    private fun frameCount(ms: Float): Int =
        (ms / 1000f * sampleRate).roundToInt().coerceAtLeast(1)

    companion object {
        private const val MIN_DELAY_MS = 10f
        private const val MAX_DELAY_MS = 2000f
        private const val MAX_FEEDBACK = 0.9f
        private const val DENOISE_OFFSET = 1e-20f
    }
}
