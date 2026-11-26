// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import java.io.File

/**
 * 单个乐器的解码音源：单声道 PCM，幅值归一化到 [-1, 1]。
 *
 * 采样率不必等于输出采样率；混音时按 [SongTimeline.OUTPUT_RATE] 重采样。
 */
data class DecodedSample(
    val pcm: FloatArray,
    /** 源采样率，混音时按输出采样率重采样。 */
    val sampleRate: Int
) {
    // FloatArray 的 equals 是引用比较，这里按内容比较以便测试断言。
    override fun equals(other: Any?): Boolean =
        this === other || (
            other is DecodedSample &&
                sampleRate == other.sampleRate &&
                pcm.contentEquals(other.pcm)
            )

    override fun hashCode(): Int = 31 * pcm.contentHashCode() + sampleRate
}

/**
 * 平台音源解码器；实现必须线程安全并响应协程取消。
 *
 * 调用方（[InstrumentSampleBank]）可能在同一时间对不同乐器并发调用 [decode]，
 * 也可能对同一文件并发请求（由 bank 去重）。取消时实现应及时停止解码并释放
 * 底层资源（codec、流句柄等），不得在取消后返回部分可用的 [DecodedSample]。
 */
fun interface NbsSampleDecoder {
    /** 解码失败返回 null，对应乐器播放时静音；不抛异常表达“缺音源”。 */
    suspend fun decode(file: File): DecodedSample?
}
