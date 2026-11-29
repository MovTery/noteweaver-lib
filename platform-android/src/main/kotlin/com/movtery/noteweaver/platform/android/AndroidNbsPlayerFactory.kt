// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.android

import android.os.Process
import com.movtery.noteweaver.audio.DiskSampleCache
import com.movtery.noteweaver.audio.InstrumentSampleBank
import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.audio.NbsPlayerEngine
import com.movtery.noteweaver.audio.NbsSampleDecoder
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.platform.android.audio.AudioTrackSink
import com.movtery.noteweaver.platform.android.audio.MediaCodecSampleDecoder
import okio.Path

/** Android 播放组件工厂 */
object AndroidNbsPlayerFactory {

    /**
     * 创建一个可独立使用或由调用方共享的 sample bank
     * @param diskCacheDirectory 非空时为解码 PCM 启用磁盘缓存，跨会话复用解码结果
     */
    @JvmStatic
    @JvmOverloads
    fun createSampleBank(
        decoder: NbsSampleDecoder = MediaCodecSampleDecoder(),
        diskCacheDirectory: Path? = null,
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
    ): InstrumentSampleBank {
        val effectiveDecoder = diskCacheDirectory
            ?.let { DiskSampleCache(delegate = decoder, cacheDirectory = it, logger = logger) }
            ?: decoder
        return InstrumentSampleBank(decoder = effectiveDecoder, logger = logger)
    }

    /**
     * 组合 core 播放引擎。调用方可以向多个引擎传入同一 [sampleBank] 复用 PCM 缓存，
     * 也可以为每个引擎创建独立 bank；sink 必须按引擎独占。
     */
    @JvmStatic
    @JvmOverloads
    fun createEngine(
        sampleBank: InstrumentSampleBank,
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP,
        sink: NbsAudioSink = AudioTrackSink(logger = logger)
    ): NbsPlayerEngine = NbsPlayerEngine(
        bank = sampleBank,
        sink = sink,
        configureAudioThread = ::configureAudioThread,
        logger = logger
    )

    /** 在 core 的实时混音线程入口调用，不影响调用工厂的线程。 */
    @JvmStatic
    fun configureAudioThread() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
    }
}
