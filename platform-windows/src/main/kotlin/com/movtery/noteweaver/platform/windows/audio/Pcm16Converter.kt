// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

/** 将 J-Ogg 输出的大端 PCM16 多声道字节流转换为单声道归一化浮点 PCM。 */
internal fun pcm16BigEndianToMonoNormalized(bytes: ByteArray, channels: Int): FloatArray {
    require(channels > 0) { "channels must be positive" }
    val frames = bytes.size / (channels * 2)
    val mono = FloatArray(frames)
    for (frame in 0 until frames) {
        var sum = 0
        for (channel in 0 until channels) {
            val index = (frame * channels + channel) * 2
            val sample = (bytes[index].toInt() shl 8) or
                (bytes[index + 1].toInt() and 0xFF)
            sum += sample
        }
        mono[frame] = (sum / channels.toFloat()) / 32768f
    }
    return mono
}

/** 把交错 PCM16 样本写入 Java Sound 所需的小端字节数组。 */
internal fun encodePcm16LittleEndian(
    pcm: ShortArray,
    sampleCount: Int,
    output: ByteArray
) {
    require(sampleCount >= 0 && sampleCount <= pcm.size) { "invalid sampleCount" }
    require(output.size >= sampleCount * 2) { "output is too small" }
    for (index in 0 until sampleCount) {
        val sample = pcm[index].toInt()
        output[index * 2] = (sample and 0xFF).toByte()
        output[index * 2 + 1] = (sample shr 8).toByte()
    }
}
