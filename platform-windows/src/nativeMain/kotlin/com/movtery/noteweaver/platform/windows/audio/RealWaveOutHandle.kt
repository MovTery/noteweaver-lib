// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.memcpy
import platform.posix.usleep
import platform.windows.HWAVEOUTVar
import platform.windows.WAVEFORMATEX
import platform.windows.WAVEHDR
import platform.windows.WHDR_DONE
import platform.windows.waveOutClose
import platform.windows.waveOutOpen
import platform.windows.waveOutPause
import platform.windows.waveOutPrepareHeader
import platform.windows.waveOutReset
import platform.windows.waveOutRestart
import platform.windows.waveOutUnprepareHeader
import platform.windows.waveOutWrite
import kotlin.concurrent.Volatile

private const val TAG = "NbsWaveOut"
private const val WAVE_FORMAT_PCM_USHORT: UShort = 1u

/** winmm 设备参数；帧率/声道数与 core 时间线输出一致。 */
internal data class WaveOutFormat(
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int = 16
) {
    val blockAlign: Int = channels * bitsPerSample / 8
}

/**
 * winmm waveOut 真实设备封装。
 *
 * 每个槽位持有一块长期 C 缓冲与一个 [WAVEHDR]：提交时把数据拷入 C 缓冲后
 * `waveOutWrite`，设备播完置 `WHDR_DONE`，收割时 `waveOutUnprepareHeader` 释放槽位。
 * 无回调模式（CALLBACK_NULL）+ 轮询收割；句柄与缓冲分配在长期内存上，
 * 随设备对象存活到进程结束。
 */
@OptIn(ExperimentalForeignApi::class)
internal class RealWaveOutHandle(
    private val format: WaveOutFormat,
    private val slotCount: Int,
    private val maxFramesPerSlot: Int,
    private var deviceId: UInt,
    private val logger: NoteWeaverLogger
) : WaveOutHandle {
    private class Slot(val header: WAVEHDR, val data: CPointer<ByteVar>) {
        /** 当前槽位承载的帧数；0 表示空闲。 */
        var frames = 0
    }

    private val waveOutRef = nativeHeap.alloc<HWAVEOUTVar>()
    private val slots = Array(slotCount) {
        Slot(
            header = nativeHeap.alloc<WAVEHDR>(),
            data = nativeHeap.allocArray(maxFramesPerSlot * format.blockAlign)
        )
    }
    private var opened = false

    @Volatile
    private var closed = false

    override fun open(): Boolean {
        if (closed || opened) return opened
        val created = memScoped {
            val waveFormat = alloc<WAVEFORMATEX>().apply {
                wFormatTag = WAVE_FORMAT_PCM_USHORT
                nChannels = format.channels.toUShort()
                nSamplesPerSec = format.sampleRate.toUInt()
                wBitsPerSample = format.bitsPerSample.toUShort()
                nBlockAlign = format.blockAlign.toUShort()
                nAvgBytesPerSec = format.sampleRate.toUInt() * format.blockAlign.toUInt()
                cbSize = 0u
            }
            // CALLBACK_NULL：无回调，依赖调用方轮询 WHDR_DONE
            waveOutOpen(
                waveOutRef.ptr,
                deviceId,
                waveFormat.ptr,
                0uL,
                0uL,
                0u
            ) == 0u
        }
        if (!created) {
            logger.warning(TAG, "waveOutOpen failed")
            return false
        }
        opened = true
        logger.info(TAG, "waveOut opened: ${format.sampleRate}Hz/${format.channels}ch, slots=$slotCount")
        return true
    }

    override fun reopen(deviceId: UInt): WaveOutRecovery {
        if (closed) return WaveOutRecovery(opened = false, discardedFrames = 0L)
        this.deviceId = deviceId
        val discardedFrames = closeDevice()
        return WaveOutRecovery(open(), discardedFrames)
    }

    override fun restart(): Boolean = callWin("waveOutRestart") { waveOutRestart(waveOutRef.value) }

    override fun pause(): Boolean = callWin("waveOutPause") { waveOutPause(waveOutRef.value) }

    override fun reset(): Boolean {
        if (closed) return false
        if (!opened) return true // 新流首次 flush 时设备尚未创建，没有数据需要丢弃
        val ok = callWin("waveOutReset") { waveOutReset(waveOutRef.value) }
        if (ok) {
            // reset 让全部 pending 槽位立即标记完成；收割释放槽位，但不计入播放消费
            pollCompletedFrames()
        }
        return ok
    }

    override fun submit(bytes: ByteArray, byteCount: Int): Boolean {
        if (closed || !opened) return false
        val maxBytes = maxFramesPerSlot * format.blockAlign
        if (byteCount <= 0 || byteCount > maxBytes || byteCount > bytes.size) return false
        val slot = slots.firstOrNull { it.frames == 0 } ?: return false
        bytes.usePinned { pinned ->
            memcpy(slot.data, pinned.addressOf(0), byteCount.toULong())
        }
        slot.header.lpData = slot.data
        slot.header.dwBufferLength = byteCount.toUInt()
        slot.header.dwFlags = 0u
        slot.header.dwLoops = 0u
        if (waveOutPrepareHeader(waveOutRef.value, slot.header.ptr, sizeOf<WAVEHDR>().toUInt()) != 0u) {
            logger.warning(TAG, "waveOutPrepareHeader failed")
            return false
        }
        if (waveOutWrite(waveOutRef.value, slot.header.ptr, sizeOf<WAVEHDR>().toUInt()) != 0u) {
            logger.warning(TAG, "waveOutWrite failed")
            waveOutUnprepareHeader(waveOutRef.value, slot.header.ptr, sizeOf<WAVEHDR>().toUInt())
            return false
        }
        slot.frames = byteCount / format.blockAlign
        return true
    }

    override fun busySlots(): Int = slots.count { it.frames > 0 }

    override fun totalSlots(): Int = slotCount

    override fun maxFramesPerSlot(): Int = maxFramesPerSlot

    override fun pollCompletedFrames(): Long {
        if (closed || !opened) return 0L
        var frames = 0L
        for (slot in slots) {
            if (slot.frames > 0 && slot.header.dwFlags and WHDR_DONE.toUInt() != 0u) {
                if (waveOutUnprepareHeader(waveOutRef.value, slot.header.ptr, sizeOf<WAVEHDR>().toUInt()) == 0u) {
                    frames += slot.frames
                    slot.frames = 0
                }
            }
        }
        return frames
    }

    /** 只观察完成标志，不取走完成帧；由 sink 随后通过 pollCompletedFrames 统一收割。 */
    override fun waitForCompletion(timeoutMillis: Int): Boolean {
        var remainingMillis = timeoutMillis.coerceAtLeast(0)
        while (true) {
            if (slots.any { it.frames > 0 && it.header.dwFlags and WHDR_DONE.toUInt() != 0u }) return true
            if (remainingMillis <= 0) return false
            val stepMillis = minOf(10, remainingMillis)
            usleep((stepMillis * 1000).toUInt())
            remainingMillis -= stepMillis
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        closeDevice()
    }

    /** 关闭当前流但保留对象，以便默认输出设备变化后重新打开。 */
    private fun closeDevice(): Long {
        if (!opened) return 0L
        val discardedFrames = slots.sumOf { it.frames.toLong() }
        waveOutReset(waveOutRef.value)
        for (slot in slots) {
            if (slot.frames > 0) {
                waveOutUnprepareHeader(waveOutRef.value, slot.header.ptr, sizeOf<WAVEHDR>().toUInt())
                slot.frames = 0
            }
        }
        if (waveOutClose(waveOutRef.value) != 0u) {
            logger.warning(TAG, "waveOutClose failed during device recovery")
        }
        opened = false
        return discardedFrames
    }

    private inline fun callWin(name: String, block: () -> UInt): Boolean {
        if (closed || !opened) return false
        return if (block() == 0u) {
            true
        } else {
            logger.warning(TAG, "$name failed")
            false
        }
    }
}
