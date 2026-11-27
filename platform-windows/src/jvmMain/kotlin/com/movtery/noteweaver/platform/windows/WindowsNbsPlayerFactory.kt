// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows

import com.movtery.noteweaver.audio.InstrumentSampleBank
import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.audio.NbsPlayerEngine
import com.movtery.noteweaver.audio.NbsSampleDecoder
import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.platform.windows.audio.JavaSoundAudioSink
import com.movtery.noteweaver.platform.windows.audio.VorbisSampleDecoder

object WindowsNbsPlayerFactory {

    /** 创建一个可独立使用或由调用方共享的 sample bank。 */
    @JvmStatic
    @JvmOverloads
    fun createSampleBank(
        decoder: NbsSampleDecoder = VorbisSampleDecoder(),
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
    ): InstrumentSampleBank = InstrumentSampleBank(decoder = decoder, logger = logger)

    /**
     * 组合 core 播放引擎。多个引擎可共享 [sampleBank]，但每个引擎必须独占 sink。
     * 默认 sink 在调用本函数时打开声卡，设备或格式不可用会在此直接抛出异常。
     */
    @JvmStatic
    @JvmOverloads
    fun createEngine(
        sampleBank: InstrumentSampleBank,
        logger: NoteWeaverLogger = NoteWeaverLogger.NOOP,
        sink: NbsAudioSink = JavaSoundAudioSink(logger = logger),
        configureAudioThread: () -> Unit = {}
    ): NbsPlayerEngine = NbsPlayerEngine(
        bank = sampleBank,
        sink = sink,
        configureAudioThread = configureAudioThread,
        logger = logger
    )
}
