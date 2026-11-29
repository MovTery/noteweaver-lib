// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.audio

import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertNull
import kotlinx.coroutines.runBlocking
import okio.Path
import okio.Path.Companion.toPath
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** 磁盘缓存测试：解码结果落盘、命中免解码、源文件变化失效、损坏条目被丢弃、超限驱逐 */
class DiskSampleCacheTest {

    private class CountingDecoder(
        private val frames: Int = 16,
        private val sample: Float = 0.5f
    ) : NbsSampleDecoder {
        val decodeCount = AtomicInteger(0)

        override suspend fun decode(file: Path): DecodedSample? {
            decodeCount.incrementAndGet()
            // 用源文件内容生成样本，便于断言源文件与缓存内容的对应关系
            return DecodedSample(
                FloatArray(frames) { sample + file.name.length },
                48_000
            )
        }
    }

    private fun newCacheDir(): Path {
        val dir = Files.createTempDirectory("noteweaver-disk-cache").toFile()
        dir.deleteOnExit()
        return dir.absolutePath.toPath()
    }

    private fun sourceFile(content: String = "1"): File {
        val file = File.createTempFile("noteweaver-src", ".ogg")
        file.deleteOnExit()
        file.writeText(content)
        return file
    }

    @Test
    fun `decoded pcm is persisted and served from disk on next request`() = runBlocking {
        val cacheDir = newCacheDir()
        val decoder = CountingDecoder()
        val cache = DiskSampleCache(decoder, cacheDir)
        val source = sourceFile()
        val sound = source.absolutePath.toPath()

        val first = cache.decode(sound)
        assertEquals(1, decoder.decodeCount.get())
        val cacheFiles = File(cacheDir.toString()).listFiles()!!.filter { it.name.endsWith(".pcm") }
        assertEquals(1, cacheFiles.size)

        val second = cache.decode(sound)
        assertEquals(1, decoder.decodeCount.get()) // 第二次直接读磁盘，不再解码
        assertNotNull(second)
        assertEquals(first!!.pcm.toList(), second!!.pcm.toList())
        assertEquals(first.sampleRate, second.sampleRate)
    }

    @Test
    fun `changed source file bypasses stale cache`() = runBlocking {
        val cacheDir = newCacheDir()
        val decoder = CountingDecoder()
        val cache = DiskSampleCache(decoder, cacheDir)
        val source = sourceFile()

        cache.decode(source.absolutePath.toPath())
        source.writeText("2")
        source.setLastModified(source.lastModified() + 2_000)
        cache.decode(source.absolutePath.toPath())

        assertEquals(2, decoder.decodeCount.get()) // 源文件变化后重新解码
    }

    @Test
    fun `decode failure is not cached`() = runBlocking {
        val cacheDir = newCacheDir()
        val cache = DiskSampleCache(
            delegate = { null },
            cacheDirectory = cacheDir
        )

        assertNull(cache.decode("missing.ogg".toPath()))

        val cacheFiles = File(cacheDir.toString()).listFiles()!!.filter { it.name.endsWith(".pcm") }
        assertEquals(0, cacheFiles.size)
    }

    @Test
    fun `corrupt cache entry is dropped and re-decoded`() = runBlocking {
        val cacheDir = newCacheDir()
        val decoder = CountingDecoder()
        val cache = DiskSampleCache(decoder, cacheDir)
        val source = sourceFile()
        val sound = source.absolutePath.toPath()

        cache.decode(sound)
        val cacheFile = File(cacheDir.toString()).listFiles()!!
            .first { it.name.endsWith(".pcm") }
        cacheFile.writeBytes(ByteArray(20)) // 截断损坏

        val decoded = cache.decode(sound)
        assertEquals(2, decoder.decodeCount.get()) // 损坏条目被丢弃后重新解码
        assertEquals(16, decoded!!.pcm.size)
    }

    @Test
    fun `oldest entries are evicted over capacity`() = runBlocking {
        val cacheDir = newCacheDir()
        val decoder = CountingDecoder()
        // 每个条目 16 帧 × 4B + 14B 头 = 78B；上限 100B 只容得下一个
        val cache = DiskSampleCache(decoder, cacheDir, maxBytes = 100)
        val first = sourceFile()
        val second = sourceFile()

        cache.decode(first.absolutePath.toPath())
        cache.decode(second.absolutePath.toPath())

        val cacheFiles = File(cacheDir.toString()).listFiles()!!.filter { it.name.endsWith(".pcm") }
        assertEquals(1, cacheFiles.size) // 旧条目被驱逐，只留最新
    }
}
