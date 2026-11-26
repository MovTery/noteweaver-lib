// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

/**
 * PCM 输出设备抽象。
 *
 * 混音线程把渲染好的交错立体声 s16 块推给设备，设备实现管理缓冲与播放头。
 * 除 [release] 外，方法只由混音线程调用；实现不需要处理多线程竞争。
 *
 * 契约要点：
 * - [writeBlocking] 应阻塞到帧被设备接受，混音线程的实时节奏依赖它做背压。
 * - [flush] 之后 [consumedFrames] 归零，随后的写入视为新流起点；
 *   混音线程同时重置写/读游标。
 * - [release] 之后所有方法都必须是安全的空操作，且不得重新打开设备。
 */
interface NbsAudioSink {
    /**
     * 已写入且已被设备播完的帧数。
     * 单调递增（实现需处理底层播放头无符号回绕）；仅在 [flush] 后归零重计。
     * 混音线程以它推进谱面播放位置，语义失真会直接表现为进度漂移。
     */
    val consumedFrames: Long

    /**
     * 设备缓冲容量（帧），仅用于描述实际输出配置。
     * 延迟创建设备的实现应在创建后更新；容量与播放头读数不参与谱面调度。
     */
    val capacityFrames: Long

    /** 设备是否处于可发声状态（已开始播放且未 pause/release）。 */
    val started: Boolean

    /**
     * 阻塞写入 [frameCount] 帧交错立体声 s16，返回实际写入的帧数。
     * 实现被 [release] 或中断时应尽快返回，不得无限期阻塞。
     */
    fun writeBlocking(pcm: ShortArray, frameCount: Int): Int

    /** 幂等启动设备播放；未打开过设备的实现在此延迟创建。 */
    fun ensureStarted()

    /** 暂停播放，保留缓冲内容。 */
    fun pause()

    /** 暂停并丢弃缓冲，随后的写入视为新流起点（[consumedFrames] 归零）。 */
    fun flush()

    /** 释放设备；之后所有调用必须是安全的空操作。 */
    fun release()
}
