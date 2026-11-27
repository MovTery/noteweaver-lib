// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.platform.windows.audio

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.io.WindowsFileSystem
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.wcstr
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.windows.GetFileAttributesW
import platform.windows.INVALID_FILE_ATTRIBUTES
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.math.abs

/**
 * stb_vorbis 原生解码冒烟：复用 JVM 测试的自包含正弦波 OGG 资源。
 * K/N 测试无类路径资源机制，按工作目录逐级探测仓库内资源路径。
 */
class StbVorbisDecoderTest {

    private val resourceCandidates = listOf(
        "platform-windows/src/jvmTest/resources/com/movtery/noteweaver/platform/windows/audio/tone-stereo-22050.ogg",
        "src/jvmTest/resources/com/movtery/noteweaver/platform/windows/audio/tone-stereo-22050.ogg",
        "../platform-windows/src/jvmTest/resources/com/movtery/noteweaver/platform/windows/audio/tone-stereo-22050.ogg"
    )

    private fun toneResource(): String =
        resourceCandidates.firstOrNull { FileSystem.SYSTEM.exists(it.toPath()) }
            ?: error("tone OGG not found; tried: $resourceCandidates; cwd=${FileSystem.SYSTEM.metadataOrNull(".".toPath())}")

    @Test
    fun `self contained ogg decodes to mono pcm at source rate`() = runTest {
        val decoded = StbVorbisDecoder(logger = NoopLogger).decode(toneResource().toPath())

        assertNotNull(decoded)
        assertEquals(22_050, decoded.sampleRate)
        assertTrue(
            decoded.pcm.size in 800..1_400,
            message = "unexpected frame count: ${decoded.pcm.size}"
        )
        assertTrue(decoded.pcm.any { abs(it) > 0.1f })
        assertTrue(decoded.pcm.all { it.isFinite() && abs(it) <= 1f })
    }

    @Test
    fun `decoded tone preserves a continuous waveform`() = runTest {
        val decoded = StbVorbisDecoder().decode(toneResource().toPath())

        assertNotNull(decoded)
        val maxDelta = decoded.pcm.asSequence()
            .zipWithNext()
            .maxOf { (first, second) -> abs(second - first) }
        assertTrue(
            maxDelta < 0.2f,
            message = "stb_vorbis decoding corrupted the waveform; max delta=$maxDelta"
        )
    }

    @Test
    fun `non ascii audio path decodes successfully`() = runTest {
        val fileSystem = WindowsFileSystem
        val target = "原生音源-バケモノ-路径测试.ogg".toPath()
        val bytes = fileSystem.read(toneResource().toPath()) { readByteArray() }
        try {
            fileSystem.write(target) { write(bytes) }
            assertWin32FileExists(target)
            assertNotNull(StbVorbisDecoder().decode(target))
            val absoluteTarget = fileSystem.canonicalize(target)
            assertTrue(absoluteTarget.isAbsolute)
            assertWin32FileExists(absoluteTarget)
            assertTrue(fileSystem.exists(absoluteTarget))
            assertNotNull(StbVorbisDecoder().decode(absoluteTarget))
        } finally {
            fileSystem.delete(target, mustExist = false)
        }
    }

    @Test
    fun `missing audio returns null`() = runTest {
        assertNull(StbVorbisDecoder().decode("missing-tone-does-not-exist.ogg".toPath()))
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun assertWin32FileExists(path: Path) = memScoped {
    // 独立走 Win32 宽字符 API，避免同一文件后端写入再读取形成假阳性。
    assertTrue(
        GetFileAttributesW(path.toString().wcstr.ptr) != INVALID_FILE_ATTRIBUTES,
        "real Windows file does not exist: $path"
    )
}

private object NoopLogger : NoteWeaverLogger {
    override fun info(tag: String, message: String) = Unit
    override fun warning(tag: String, message: String) = Unit
}
