// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.io

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.cinterop.wcstr
import okio.Buffer
import okio.FileHandle
import okio.FileMetadata
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.Source
import okio.Timeout
import platform.windows.BY_HANDLE_FILE_INFORMATION
import platform.windows.CloseHandle
import platform.windows.CreateDirectoryW
import platform.windows.CreateFileW
import platform.windows.DeleteFileW
import platform.windows.ERROR_ALREADY_EXISTS
import platform.windows.ERROR_DIRECTORY
import platform.windows.ERROR_FILE_NOT_FOUND
import platform.windows.ERROR_NO_MORE_FILES
import platform.windows.ERROR_PATH_NOT_FOUND
import platform.windows.FILE_APPEND_DATA
import platform.windows.FILE_ATTRIBUTE_DIRECTORY
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_FLAG_BACKUP_SEMANTICS
import platform.windows.FILE_SHARE_DELETE
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.FindClose
import platform.windows.FindFirstFileW
import platform.windows.FindNextFileW
import platform.windows.FlushFileBuffers
import platform.windows.GENERIC_READ
import platform.windows.GENERIC_WRITE
import platform.windows.GetFileInformationByHandle
import platform.windows.GetFullPathNameW
import platform.windows.GetLastError
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.MOVEFILE_REPLACE_EXISTING
import platform.windows.MoveFileExW
import platform.windows.OPEN_ALWAYS
import platform.windows.OPEN_EXISTING
import platform.windows.CREATE_ALWAYS
import platform.windows.CREATE_NEW
import platform.windows.ReadFile
import platform.windows.RemoveDirectoryW
import platform.windows.WIN32_FIND_DATAW
import platform.windows.WriteFile

private const val IO_BUFFER_SIZE = 8192
private const val WINDOWS_TO_UNIX_EPOCH_100NS = 116_444_736_000_000_000UL

/** MinGW 的 okio POSIX 后端使用 CRT 窄字符路径；这里统一改用 Win32 UTF-16 文件 API。 */
@OptIn(ExperimentalForeignApi::class)
object WindowsFileSystem : FileSystem() {

    /** 展开相对路径与 `.`/`..`，Windows 无法展开时保留原路径。 */
    fun fullPath(path: Path): Path = memScoped {
        val input = path.toString()
        val required = GetFullPathNameW(input.wcstr.ptr, 0u, null, null)
        if (required == 0u || required > Int.MAX_VALUE.toUInt()) return@memScoped path
        val buffer = allocArray<UShortVar>(required.toInt())
        val length = GetFullPathNameW(input.wcstr.ptr, required, buffer, null)
        if (length == 0u || length >= required) return@memScoped path
        buffer.toKString().toPath(normalize = true)
    }

    override fun canonicalize(path: Path): Path {
        val result = fullPath(path)
        if (metadataOrNull(result) == null) throw FileNotFoundException("no such file: $path")
        return result
    }

    override fun metadataOrNull(path: Path): FileMetadata? = memScoped {
        val handle = openFile(
            path = path,
            desiredAccess = 0u,
            creationDisposition = OPEN_EXISTING.toUInt(),
            flagsAndAttributes = FILE_FLAG_BACKUP_SEMANTICS.toUInt(),
            missingReturnsNull = true
        ) ?: return@memScoped null
        try {
            val info = alloc<BY_HANDLE_FILE_INFORMATION>()
            if (GetFileInformationByHandle(handle, info.ptr) == 0) {
                throw win32IOException("read metadata", path)
            }
            val isDirectory = info.dwFileAttributes and FILE_ATTRIBUTE_DIRECTORY.toUInt() != 0u
            FileMetadata(
                isRegularFile = !isDirectory,
                isDirectory = isDirectory,
                size = combine(info.nFileSizeHigh, info.nFileSizeLow),
                lastModifiedAtMillis = fileTimeToUnixMillis(
                    info.ftLastWriteTime.dwHighDateTime,
                    info.ftLastWriteTime.dwLowDateTime
                )
            )
        } finally {
            CloseHandle(handle)
        }
    }

    override fun list(dir: Path): List<Path> = listOrThrow(dir)

    override fun listOrNull(dir: Path): List<Path>? = try {
        listOrThrow(dir)
    } catch (_: IOException) {
        null
    }

    private fun listOrThrow(dir: Path): List<Path> = memScoped {
        val data = alloc<WIN32_FIND_DATAW>()
        val pattern = (dir / "*").toString()
        val handle = FindFirstFileW(pattern.wcstr.ptr, data.ptr)
        if (handle == null || handle == INVALID_HANDLE_VALUE) {
            throw win32IOException("list directory", dir)
        }
        try {
            val result = mutableListOf<Path>()
            while (true) {
                val name = data.cFileName.toKString()
                if (name != "." && name != "..") result += dir / name
                if (FindNextFileW(handle, data.ptr) == 0) {
                    val error = GetLastError()
                    if (error != ERROR_NO_MORE_FILES.toUInt()) {
                        throw win32IOException("list directory", dir, error)
                    }
                    break
                }
            }
            result.sort()
            result
        } finally {
            FindClose(handle)
        }
    }

    // 当前库不使用随机访问句柄，保留 okio 的默认实现。
    override fun openReadOnly(file: Path): FileHandle = FileSystem.SYSTEM.openReadOnly(file)

    override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
        FileSystem.SYSTEM.openReadWrite(file, mustCreate, mustExist)

    override fun source(file: Path): Source {
        val handle = openFile(file, GENERIC_READ, OPEN_EXISTING.toUInt(), FILE_ATTRIBUTE_NORMAL.toUInt())
            ?: throw FileNotFoundException("no such file: $file")
        return WindowsSource(handle, file)
    }

    override fun sink(file: Path, mustCreate: Boolean): Sink {
        val disposition = (if (mustCreate) CREATE_NEW else CREATE_ALWAYS).toUInt()
        val handle = openFile(file, GENERIC_WRITE.toUInt(), disposition, FILE_ATTRIBUTE_NORMAL.toUInt())
            ?: throw FileNotFoundException("no such file: $file")
        return WindowsSink(handle, file)
    }

    override fun appendingSink(file: Path, mustExist: Boolean): Sink {
        val disposition = (if (mustExist) OPEN_EXISTING else OPEN_ALWAYS).toUInt()
        val handle = openFile(file, FILE_APPEND_DATA.toUInt(), disposition, FILE_ATTRIBUTE_NORMAL.toUInt())
            ?: throw FileNotFoundException("no such file: $file")
        return WindowsSink(handle, file)
    }

    override fun createDirectory(dir: Path, mustCreate: Boolean) = memScoped {
        if (CreateDirectoryW(dir.toString().wcstr.ptr, null) != 0) return@memScoped
        val error = GetLastError()
        if (error == ERROR_ALREADY_EXISTS.toUInt() && !mustCreate && metadataOrNull(dir)?.isDirectory == true) {
            return@memScoped
        }
        throw win32IOException("create directory", dir, error)
    }

    override fun atomicMove(source: Path, target: Path) = memScoped {
        if (MoveFileExW(
                source.toString().wcstr.ptr,
                target.toString().wcstr.ptr,
                MOVEFILE_REPLACE_EXISTING.toUInt()
            ) == 0
        ) {
            throw win32IOException("move $source to $target", target)
        }
    }

    override fun delete(path: Path, mustExist: Boolean) {
        val metadata = metadataOrNull(path)
        if (metadata == null) {
            if (mustExist) throw FileNotFoundException("no such file: $path")
            return
        }
        memScoped {
            val deleted = if (metadata.isDirectory) {
                RemoveDirectoryW(path.toString().wcstr.ptr)
            } else {
                DeleteFileW(path.toString().wcstr.ptr)
            }
            if (deleted == 0) throw win32IOException("delete", path)
        }
    }

    override fun createSymlink(source: Path, target: Path) = FileSystem.SYSTEM.createSymlink(source, target)

    private fun openFile(
        path: Path,
        desiredAccess: UInt,
        creationDisposition: UInt,
        flagsAndAttributes: UInt,
        missingReturnsNull: Boolean = false
    ): HANDLE? = memScoped {
        val handle = CreateFileW(
            lpFileName = path.toString().wcstr.ptr,
            dwDesiredAccess = desiredAccess,
            dwShareMode = FILE_SHARE_READ.toUInt() or FILE_SHARE_WRITE.toUInt() or FILE_SHARE_DELETE.toUInt(),
            lpSecurityAttributes = null,
            dwCreationDisposition = creationDisposition,
            dwFlagsAndAttributes = flagsAndAttributes,
            hTemplateFile = null
        )
        if (handle == null || handle == INVALID_HANDLE_VALUE) {
            val error = GetLastError()
            if (missingReturnsNull && isMissingPathError(error)) return@memScoped null
            if (isMissingPathError(error)) throw FileNotFoundException("no such file: $path")
            throw win32IOException("open", path, error)
        }
        handle
    }

    private fun combine(high: UInt, low: UInt): Long =
        ((high.toULong() shl 32) or low.toULong()).toLong()

    private fun fileTimeToUnixMillis(high: UInt, low: UInt): Long? {
        val ticks = (high.toULong() shl 32) or low.toULong()
        if (ticks < WINDOWS_TO_UNIX_EPOCH_100NS) return null
        return ((ticks - WINDOWS_TO_UNIX_EPOCH_100NS) / 10_000UL).toLong()
    }

    private fun isMissingPathError(error: UInt): Boolean =
        error == ERROR_FILE_NOT_FOUND.toUInt() ||
            error == ERROR_PATH_NOT_FOUND.toUInt() ||
            error == ERROR_DIRECTORY.toUInt()

    private fun win32IOException(operation: String, path: Path, error: UInt = GetLastError()) =
        IOException("$operation failed: $path (Win32 error $error)")
}

@OptIn(ExperimentalForeignApi::class)
private class WindowsSource(
    private val handle: HANDLE,
    private val file: Path
) : Source {
    private val bytes = ByteArray(IO_BUFFER_SIZE)
    private var closed = false

    override fun read(sink: Buffer, byteCount: Long): Long {
        require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
        check(!closed) { "closed" }
        if (byteCount == 0L) return 0L
        val requested = minOf(byteCount, bytes.size.toLong()).toInt()
        val read = memScoped {
            val count = alloc<UIntVar>()
            val succeeded = bytes.usePinned { pinned ->
                ReadFile(handle, pinned.addressOf(0), requested.toUInt(), count.ptr, null)
            }
            if (succeeded == 0) throw IOException("read failed: $file (Win32 error ${GetLastError()})")
            count.value.toInt()
        }
        if (read == 0) return -1L
        sink.write(bytes, 0, read)
        return read.toLong()
    }

    override fun timeout(): Timeout = Timeout.NONE

    override fun close() {
        if (closed) return
        closed = true
        CloseHandle(handle)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class WindowsSink(
    private val handle: HANDLE,
    private val file: Path
) : Sink {
    private val bytes = ByteArray(IO_BUFFER_SIZE)
    private var closed = false

    override fun write(source: Buffer, byteCount: Long) {
        check(!closed) { "closed" }
        var remaining = byteCount
        while (remaining > 0L) {
            val requested = minOf(remaining, bytes.size.toLong()).toInt()
            val read = source.read(bytes, 0, requested)
            check(read == requested) { "source exhausted: $read != $requested" }
            writeFully(bytes, requested)
            remaining -= requested
        }
    }

    private fun writeFully(bytes: ByteArray, byteCount: Int) {
        var offset = 0
        while (offset < byteCount) {
            val written = memScoped {
                val count = alloc<UIntVar>()
                val succeeded = bytes.usePinned { pinned ->
                    WriteFile(
                        handle,
                        pinned.addressOf(offset),
                        (byteCount - offset).toUInt(),
                        count.ptr,
                        null
                    )
                }
                if (succeeded == 0) throw IOException("write failed: $file (Win32 error ${GetLastError()})")
                count.value.toInt()
            }
            if (written <= 0) throw IOException("write made no progress: $file")
            offset += written
        }
    }

    override fun flush() {
        check(!closed) { "closed" }
        if (FlushFileBuffers(handle) == 0) throw IOException("flush failed: $file (Win32 error ${GetLastError()})")
    }

    override fun timeout(): Timeout = Timeout.NONE

    override fun close() {
        if (closed) return
        closed = true
        CloseHandle(handle)
    }
}
