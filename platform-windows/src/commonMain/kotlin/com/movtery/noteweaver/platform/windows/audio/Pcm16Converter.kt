// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

/** 把交错 PCM16 样本从 [offsetInSamples] 起写入输出设备所需的小端字节数组。 */
internal fun encodePcm16LittleEndian(
    pcm: ShortArray,
    offsetInSamples: Int,
    sampleCount: Int,
    output: ByteArray
) {
    require(offsetInSamples >= 0) { "invalid offsetInSamples" }
    require(sampleCount >= 0 && offsetInSamples + sampleCount <= pcm.size) { "invalid sampleCount" }
    require(output.size >= sampleCount * 2) { "output is too small" }
    for (index in 0 until sampleCount) {
        val sample = pcm[offsetInSamples + index].toInt()
        output[index * 2] = (sample and 0xFF).toByte()
        output[index * 2 + 1] = (sample shr 8).toByte()
    }
}
