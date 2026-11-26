// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 将平台输出的小端 PCM16 多声道字节流转换为单声道归一化浮点 PCM。 */
internal fun pcm16ToMonoNormalized(bytes: ByteArray, channels: Int): FloatArray {
    require(channels > 0) { "channels must be positive" }
    val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val frames = shorts.remaining() / channels
    val mono = FloatArray(frames)
    for (frame in 0 until frames) {
        var sum = 0
        for (channel in 0 until channels) {
            sum += shorts.get(frame * channels + channel).toInt()
        }
        mono[frame] = (sum / channels.toFloat()) / 32768f
    }
    return mono
}
