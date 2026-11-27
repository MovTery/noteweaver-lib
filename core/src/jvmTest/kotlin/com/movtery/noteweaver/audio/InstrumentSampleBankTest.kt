// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import com.movtery.noteweaver.sound.InstrumentSound
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNotSame
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertSame
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 音源缓存测试：命中不重解码、超上限按最久未用驱逐、失败不缓存、不同音源不冲突 */
class InstrumentSampleBankTest {

    private fun sound(instrument: Int) = InstrumentSound(instrument, "fake$instrument".toPath())

    private fun bank(
        maxCacheBytes: Long = 1024 * 1024,
        decodeCount: AtomicInteger = AtomicInteger(0),
        framesPerSample: Int = 16
    ): InstrumentSampleBank {
        return InstrumentSampleBank(
            maxCacheBytes = maxCacheBytes,
            decoder = {
                decodeCount.incrementAndGet()
                DecodedSample(FloatArray(framesPerSample) { 0.5f }, 48_000)
            }
        )
    }

    @Test
    fun `cached sample is not decoded twice`() = runBlocking {
        val decodeCount = AtomicInteger(0)
        val bank = bank(decodeCount = decodeCount)

        val first = bank.getSample(sound(0))
        val second = bank.getSample(sound(0))

        assertEquals(1, decodeCount.get())
        assertSame(first, second)
    }

    @Test
    fun `concurrent requests decode the same file only once`() = runBlocking {
        val decodeCount = AtomicInteger(0)
        val bank = InstrumentSampleBank(
            decoder = {
                decodeCount.incrementAndGet()
                delay(20)
                DecodedSample(FloatArray(16) { 0.5f }, 48_000)
            }
        )

        val samples = (0 until 8).map {
            async { bank.getSample(sound(0)) }
        }.awaitAll()

        assertEquals(1, decodeCount.get())
        samples.forEach { assertSame(samples.first(), it) }
    }

    @Test
    fun `least recently used sample is evicted over capacity`() = runBlocking {
        val decodeCount = AtomicInteger(0)
        // 上限 100B，每个样本 16 帧 × 4B = 64B：装第二个时驱逐最久未用的第一个
        val bank = bank(maxCacheBytes = 100, decodeCount = decodeCount)

        val first = bank.getSample(sound(0))
        bank.getSample(sound(1))
        val reloaded = bank.getSample(sound(0))

        assertEquals(3, decodeCount.get())
        assertNotSame(first, reloaded)
    }

    @Test
    fun `decode failure is not cached`() = runBlocking {
        val decodeCount = AtomicInteger(0)
        val bank = InstrumentSampleBank(
            decoder = {
                decodeCount.incrementAndGet()
                null
            }
        )

        assertNull(bank.getSample(sound(0)))
        assertNull(bank.getSample(sound(0)))

        assertEquals(2, decodeCount.get()) // 失败结果不缓存，每次重试解码
    }

    @Test
    fun `same instrument id with different sound files does not collide`() = runBlocking {
        // 自定义乐器 ID 仅谱面内有效：A 谱面的 16 号与 B 谱面的 16 号是不同音源，不能共用缓存
        val bank = InstrumentSampleBank(
            decoder = { file -> DecodedSample(FloatArray(4) { file.name.hashCode().toFloat() }, 48_000) }
        )
        val songA = InstrumentSound(16, "fakeA/orb.ogg".toPath())
        val songB = InstrumentSound(16, "fakeB/firework.ogg".toPath())

        val sampleA = bank.getSample(songA)
        val sampleB = bank.getSample(songB)
        val sampleAAgain = bank.getSample(songA)

        assertNotSame(sampleA, sampleB)
        assertSame(sampleA, sampleAAgain)
    }

    @Test
    fun `changed file metadata invalidates cached pcm`() = runBlocking {
        val file = File.createTempFile("noteweaver-sample", ".ogg")
        val decodeCount = AtomicInteger(0)
        try {
            file.writeText("1")
            val bank = InstrumentSampleBank(
                decoder = { source ->
                    decodeCount.incrementAndGet()
                    DecodedSample(floatArrayOf(source.toFile().readText().toFloat()), 48_000)
                }
            )
            val sound = InstrumentSound(0, file.absolutePath.toPath())

            val first = bank.getSample(sound)
            file.writeText("2")
            file.setLastModified(file.lastModified() + 2_000)
            val second = bank.getSample(sound)

            assertEquals(2, decodeCount.get())
            assertEquals(1f, first!!.pcm.single(), 0f)
            assertEquals(2f, second!!.pcm.single(), 0f)
            assertNotSame(first, second)
        } finally {
            file.delete()
        }
    }
}
