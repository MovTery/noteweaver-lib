// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

/**
 * winmm waveOut 设备的薄封装，阻塞与记账逻辑在 [WaveOutAudioSink]。
 *
 * 语义约定：
 * - [submit] 提交一段已就绪的小端 PCM16 数据立即返回（设备异步播放）；
 *   成功后该段数据视为已被设备接受，槽位由实现管理。
 * - [pollCompletedFrames] 非阻塞收割已播放完的槽位，返回本次收割帧数。
 * - [waitForCompletion] 阻塞等待至少一个槽位完成或超时。
 * - [reset] 丢弃全部未播数据（不计入消费），暂停设备。
 */
internal data class WaveOutRecovery(
    val opened: Boolean,
    val discardedFrames: Long
)

internal interface WaveOutHandle {
    /** 设备打开是否成功。 */
    fun open(): Boolean

    /** 关闭当前设备并在指定 waveOut 设备上重新打开，返回被丢弃的已提交帧数。 */
    fun reopen(deviceId: UInt): WaveOutRecovery

    /** 开始/恢复播放（waveOutRestart）。 */
    fun restart(): Boolean

    /** 暂停播放，未播数据保留（waveOutPause）。 */
    fun pause(): Boolean

    /** 丢弃全部未播数据并暂停设备（waveOutReset）。 */
    fun reset(): Boolean

    /**
     * 提交一段 PCM 数据；缓冲槽位已满时返回 false，调用方应先收割再重试。
     * @param bytes 小端 PCM16 数据；实现内部持有副本，返回后调用方可复用缓冲
     */
    fun submit(bytes: ByteArray, byteCount: Int): Boolean

    /** 当前占用（已提交未完成）的槽位数。 */
    fun busySlots(): Int

    /** 总槽位数；容量 = 槽位数 × 每槽帧数上限。 */
    fun totalSlots(): Int

    /** 每槽可承载的最大帧数。 */
    fun maxFramesPerSlot(): Int

    /** 非阻塞收割完成槽位；返回本次收割的帧数（已完成播放）。 */
    fun pollCompletedFrames(): Long

    /**
     * 阻塞观察至少一个槽位完成；只等待，不取走完成帧数。
     * 调用方随后通过 [pollCompletedFrames] 统一收割并记账。
     * @return true 表示有槽位完成；false 表示超时或等待失败
     */
    fun waitForCompletion(timeoutMillis: Int): Boolean

    /** 终态关闭：丢弃未播数据、释放全部槽位与设备；之后所有调用都是安全空操作。 */
    fun close()
}
