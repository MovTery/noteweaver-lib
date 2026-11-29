// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalForeignApi::class)

package com.movtery.noteweaver.interop.windows

import com.movtery.noteweaver.audio.NbsAudioSink
import com.movtery.noteweaver.interop.windows.abi.NwEffects
import com.movtery.noteweaver.interop.windows.abi.NwSnapshot
import com.movtery.noteweaver.interop.windows.abi.NW_ERROR
import com.movtery.noteweaver.interop.windows.abi.NW_MODE_REPEAT_ONE
import com.movtery.noteweaver.interop.windows.abi.NW_OK
import com.movtery.noteweaver.io.WindowsFileSystem
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKStringFromUtf8
import kotlinx.cinterop.value
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import okio.Path.Companion.toPath
import platform.windows.GetCurrentProcessId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NwAbiTest {
    @Test
    fun `c abi scans unicode library and controls player`() {
        val root = "noteweaver-interop-test-${GetCurrentProcessId()}".toPath()
        val library = root / "曲库-バケモノ"
        val gameHome = root / "游戏目录"
        val songFile = library / "バケモノの唄.nbs"
        WindowsFileSystem.deleteRecursively(root, mustExist = false)
        WindowsFileSystem.createDirectories(library)
        WindowsFileSystem.write(songFile) { write(nbsBytes("Café", "Author")) }
        audioSinkFactoryForTest = ::ImmediateAudioSink
        try {
            memScoped {
                val createError = allocArray<ByteVar>(256)
                val session = assertNotNull(
                    nwSessionCreate(
                        gameHome.toString().cstr.ptr,
                        library.toString().cstr.ptr,
                        createError,
                        256
                    ),
                    createError.toKStringFromUtf8()
                )
                try {
                    assertEquals(1u, nwAbiVersion())
                    assertEquals(NW_OK, nwRefreshLibrary(session))
                    await {
                        val snapshot = readSnapshot(session)
                        !snapshot.isRefreshing && snapshot.libraryCount == 1
                    }
                    assertEquals("Café", copyString { output, capacity ->
                        nwCopyLibraryTitle(session, 0, output, capacity)
                    })
                    assertEquals("Author", copyString { output, capacity ->
                        nwCopyLibraryAuthor(session, 0, output, capacity)
                    })
                    assertEquals(songFile.toString(), copyString { output, capacity ->
                        nwCopyLibraryPath(session, 0, output, capacity)
                    })
                    assertCopyDoesNotTruncate { output, capacity ->
                        nwCopyLibraryTitle(session, 0, output, capacity)
                    }

                    assertEquals(NW_OK, nwSelectSong(session, 0))
                    await {
                        val snapshot = readSnapshot(session)
                        snapshot.selectedIndex == 0 && !snapshot.isLoading && snapshot.totalTicks == 1
                    }
                    assertEquals("Café", copyString { output, capacity ->
                        nwCopySelectedTitle(session, output, capacity)
                    })
                    assertEquals("Author", copyString { output, capacity ->
                        nwCopySelectedAuthor(session, output, capacity)
                    })

                    // 曲库条目规格：tempo 100 → 1.0 tps，有效 tick 数 1
                    memScoped {
                        val lengthTicks = alloc<IntVar>()
                        val tempo = alloc<FloatVar>()
                        assertEquals(NW_OK, nwLibraryEntrySpecs(session, 0, lengthTicks.ptr, tempo.ptr))
                        assertEquals(1, lengthTicks.value)
                        assertEquals(1.0f, tempo.value)
                        assertEquals(NW_OK, nwLibraryEntrySpecs(session, 0, null, null))
                    }
                    assertEquals(NW_ERROR, nwLibraryEntrySpecs(session, 99, null, null))

                    // 选中谱面的结构 dump：字段与事件与 fixture 一致
                    val songJson = copyString { output, capacity ->
                        nwCopySongJson(session, output, capacity)
                    }
                    assertTrue(songJson.contains("\"title\":\"Café\""))
                    val songDump = Json.parseToJsonElement(songJson).jsonObject
                    assertEquals(1, songDump["lengthTicks"]?.jsonPrimitive?.int)
                    assertEquals(1.0f, songDump["tempo"]?.jsonPrimitive?.float)
                    assertEquals(2, songDump["tickFrames"]?.jsonArray?.size)
                    val events = songDump["events"]?.jsonArray
                    assertNotNull(events)
                    assertEquals(1, events.size)
                    assertEquals(45, events[0].jsonObject["k"]?.jsonPrimitive?.int)
                    assertCopyDoesNotTruncate { output, capacity ->
                        nwCopySongJson(session, output, capacity)
                    }

                    assertEquals(NW_OK, nwSetVolume(session, 0.25f))
                    assertEquals(NW_OK, nwSetOutputDevice(session, "".cstr.ptr))
                    assertEquals("[]", copyString { output, capacity ->
                        nwCopyOutputDevicesJson(session, output, capacity)
                    })
                    assertEquals(NW_OK, nwSetPlaybackMode(session, NW_MODE_REPEAT_ONE.toInt()))
                    await {
                        val snapshot = readSnapshot(session)
                        snapshot.volume == 0.25f && snapshot.playbackMode == NW_MODE_REPEAT_ONE.toInt()
                    }
                    updateEffects(session)
                    await { readEchoWet(session) == 0.4f }

                    assertEquals(NW_ERROR, nwSelectSong(session, 99))
                    assertTrue(copyString { output, capacity -> nwCopyError(session, output, capacity) }
                        .contains("index"))
                    assertEquals(NW_ERROR, nwSetVolume(session, Float.NaN))
                    assertEquals(NW_OK, nwClearError(session))
                    assertEquals("", copyString { output, capacity -> nwCopyError(session, output, capacity) })
                    assertEquals(NW_OK, nwSeekTick(session, 0))
                    assertEquals(NW_OK, nwPause(session))
                } finally {
                    nwSessionDestroy(session)
                }
            }
        } finally {
            audioSinkFactoryForTest = null
            WindowsFileSystem.deleteRecursively(root, mustExist = false)
        }
    }

    @Test
    fun `c abi song dump is empty before selection`() {
        val root = "noteweaver-interop-test-empty-${GetCurrentProcessId()}".toPath()
        val library = root / "library"
        val gameHome = root / "game"
        WindowsFileSystem.deleteRecursively(root, mustExist = false)
        WindowsFileSystem.createDirectories(library)
        audioSinkFactoryForTest = ::ImmediateAudioSink
        try {
            memScoped {
                val createError = allocArray<ByteVar>(256)
                val session = assertNotNull(
                    nwSessionCreate(
                        gameHome.toString().cstr.ptr,
                        library.toString().cstr.ptr,
                        createError,
                        256
                    ),
                    createError.toKStringFromUtf8()
                )
                try {
                    assertEquals(NW_OK, nwRefreshLibrary(session))
                    await { val snapshot = readSnapshot(session); !snapshot.isRefreshing }
                    assertEquals("", copyString { output, capacity ->
                        nwCopySongJson(session, output, capacity)
                    })
                } finally {
                    nwSessionDestroy(session)
                }
            }
        } finally {
            audioSinkFactoryForTest = null
            WindowsFileSystem.deleteRecursively(root, mustExist = false)
        }
    }

    @Test
    fun `c abi loads library from host path list`() {
        val root = "noteweaver-interop-paths-${GetCurrentProcessId()}".toPath()
        val outside = root / "音乐"
        val gameHome = root / "游戏目录"
        val emptyLibrary = root / "empty"
        val first = outside / "first.nbs"
        val second = outside / "nested" / "second.nbs"
        val broken = outside / "broken.nbs"
        WindowsFileSystem.deleteRecursively(root, mustExist = false)
        WindowsFileSystem.createDirectories(emptyLibrary)
        WindowsFileSystem.createDirectories(second.parent!!)
        WindowsFileSystem.write(first) { write(nbsBytes("First", "Author A")) }
        WindowsFileSystem.write(second) { write(nbsBytes("Second", "Author B")) }
        WindowsFileSystem.write(broken) { write(byteArrayOf(1, 2, 3)) }
        audioSinkFactoryForTest = ::ImmediateAudioSink
        try {
            memScoped {
                val createError = allocArray<ByteVar>(256)
                val session = assertNotNull(
                    nwSessionCreate(
                        gameHome.toString().cstr.ptr,
                        emptyLibrary.toString().cstr.ptr,
                        createError,
                        256
                    ),
                    createError.toKStringFromUtf8()
                )
                try {
                    // 路径在 library 根之外：列表直接生效且顺序与宿主给定一致
                    val pathsJson = listOf(first, second, broken)
                        .joinToString(prefix = "[", postfix = "]") {
                            "\"${it.toString().replace("\\", "\\\\")}\""
                        }
                    assertEquals(NW_OK, nwLoadLibraryPaths(session, pathsJson.cstr.ptr, createError, 256))
                    await {
                        val snapshot = readSnapshot(session)
                        !snapshot.isRefreshing && snapshot.libraryCount == 2
                    }
                    assertEquals("First", copyString { output, capacity ->
                        nwCopyLibraryTitle(session, 0, output, capacity)
                    })
                    assertEquals("Author B", copyString { output, capacity ->
                        nwCopyLibraryAuthor(session, 1, output, capacity)
                    })

                    assertEquals(NW_OK, nwSelectSong(session, 1))
                    await {
                        val snapshot = readSnapshot(session)
                        snapshot.selectedIndex == 1 && !snapshot.isLoading && snapshot.totalTicks == 1
                    }
                    assertEquals("Second", copyString { output, capacity ->
                        nwCopySelectedTitle(session, output, capacity)
                    })

                    // 空数组清空曲库
                    assertEquals(NW_OK, nwLoadLibraryPaths(session, "[]".cstr.ptr, createError, 256))
                    await {
                        val snapshot = readSnapshot(session)
                        !snapshot.isRefreshing && snapshot.libraryCount == 0
                    }

                    // 非法 JSON 与非法路径报错且可读
                    assertEquals(NW_ERROR, nwLoadLibraryPaths(session, "not json".cstr.ptr, createError, 256))
                    assertTrue(copyString { output, capacity -> nwCopyError(session, output, capacity) }.isNotEmpty())
                    assertEquals(NW_ERROR, nwLoadLibraryPaths(session, "[\"\"]".cstr.ptr, createError, 256))
                } finally {
                    nwSessionDestroy(session)
                }
            }
        } finally {
            audioSinkFactoryForTest = null
            WindowsFileSystem.deleteRecursively(root, mustExist = false)
        }
    }

    private fun readSnapshot(session: COpaquePointer): SnapshotView = memScoped {
        val snapshot = alloc<NwSnapshot>()
        snapshot.struct_size = sizeOf<NwSnapshot>().toUInt()
        assertEquals(NW_OK, nwGetSnapshot(session, snapshot.ptr))
        SnapshotView(
            isRefreshing = snapshot.is_refreshing != 0,
            isLoading = snapshot.is_loading != 0,
            libraryCount = snapshot.library_count,
            selectedIndex = snapshot.selected_index,
            totalTicks = snapshot.total_ticks,
            volume = snapshot.volume,
            playbackMode = snapshot.playback_mode
        )
    }

    private fun updateEffects(session: COpaquePointer) = memScoped {
        val effects = alloc<NwEffects>()
        effects.struct_size = sizeOf<NwEffects>().toUInt()
        effects.filter_enabled = 0
        effects.lowpass_hz = 20_000f
        effects.highpass_hz = 20f
        effects.echo_enabled = 1
        effects.echo_delay_ms = 100f
        effects.echo_feedback = 0.2f
        effects.echo_wet = 0.4f
        effects.reverb_enabled = 0
        effects.reverb_room_size = 0.8f
        effects.reverb_damping = 0.15f
        effects.reverb_wet = 0.1f
        assertEquals(NW_OK, nwSetEffects(session, effects.ptr))
    }

    private fun readEchoWet(session: COpaquePointer): Float = memScoped {
        val effects = alloc<NwEffects>()
        effects.struct_size = sizeOf<NwEffects>().toUInt()
        assertEquals(NW_OK, nwGetEffects(session, effects.ptr))
        effects.echo_wet
    }

    private fun copyString(copy: (CPointer<ByteVar>?, Int) -> Int): String = memScoped {
        val required = copy(null, 0)
        assertTrue(required >= 0)
        val output = allocArray<ByteVar>(required + 1)
        assertEquals(required, copy(output, required + 1))
        output.toKStringFromUtf8()
    }

    private fun assertCopyDoesNotTruncate(copy: (CPointer<ByteVar>?, Int) -> Int) = memScoped {
        val required = copy(null, 0)
        val output = allocArray<ByteVar>(1)
        assertEquals(required, copy(output, 1))
        assertEquals(0.toByte(), output[0])
    }

    private fun await(condition: () -> Boolean) = runBlocking {
        withTimeout(5_000) {
            while (!condition()) delay(10)
        }
    }
}

private data class SnapshotView(
    val isRefreshing: Boolean,
    val isLoading: Boolean,
    val libraryCount: Int,
    val selectedIndex: Int,
    val totalTicks: Int,
    val volume: Float,
    val playbackMode: Int
)

private class ImmediateAudioSink : NbsAudioSink {
    private var consumed = 0L
    private var running = false
    override val consumedFrames: Long get() = consumed
    override val capacityFrames: Long = 2_400
    override val started: Boolean get() = running

    override fun writeBlocking(pcm: ShortArray, frameCount: Int): Int {
        running = true
        consumed += frameCount
        return frameCount
    }

    override fun ensureStarted() {
        running = true
    }

    override fun pause() {
        running = false
    }

    override fun flush() {
        running = false
        consumed = 0
    }

    override fun release() {
        running = false
    }
}

private fun nbsBytes(title: String, author: String): ByteArray {
    val output = Buffer()
    output.writeShortLe(1)
    output.writeShortLe(1)
    output.writeNbsString(title)
    output.writeNbsString(author)
    output.writeNbsString("")
    output.writeNbsString("")
    output.writeShortLe(100)
    output.writeByte(0)
    output.writeByte(0)
    output.writeByte(4)
    repeat(5) { output.writeIntLe(0) }
    output.writeNbsString("")
    output.writeShortLe(1)
    output.writeShortLe(1)
    output.writeByte(0)
    output.writeByte(45)
    output.writeShortLe(0)
    output.writeShortLe(0)
    output.writeNbsString("")
    output.writeByte(100)
    output.writeByte(0)
    return output.readByteArray()
}

private fun Buffer.writeNbsString(value: String) {
    // NBS 字符串按 Latin-1 字节保存，测试标题包含 é 以验证 C API 的 UTF-8 输出。
    val bytes = ByteArray(value.length) { value[it].code.toByte() }
    writeIntLe(bytes.size)
    write(bytes)
}
