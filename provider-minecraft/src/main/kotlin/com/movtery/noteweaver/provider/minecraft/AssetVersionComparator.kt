// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft

/**
 * assets 索引所需的窄化版本比较
 */
internal object AssetVersionComparator {
    private val releasePattern = Regex("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?(.*)$")
    private val snapshotPattern = Regex("^(\\d{2})w(\\d{2})([a-z])(?:_unobfuscated)?$")

    /** 按解析优先级降序比较两个版本标记 */
    fun compareDescending(a: String, b: String): Int {
        val aNum = a.toIntOrNull()
        val bNum = b.toIntOrNull()
        if (aNum != null && bNum != null) return bNum.compareTo(aNum)
        if (aNum != null) return -1
        if (bNum != null) return 1

        val aFormal = parseFormal(a)
        val bFormal = parseFormal(b)
        if (aFormal != null && bFormal != null) return bFormal.compareTo(aFormal)
        if (aFormal != null) return -1
        if (bFormal != null) return 1
        return a.compareTo(b)
    }

    private fun parseFormal(value: String): FormalVersion? {
        parseRelease(value)?.let { return it }
        parseSnapshot(value)?.let { return it }
        return parseOld(value)
    }

    private fun parseRelease(value: String): Release? {
        val match = releasePattern.matchEntire(value) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        if (major != 1 && major < 26) return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].ifEmpty { "0" }.toIntOrNull() ?: return null
        val suffix = match.groupValues[4]
        val (rank, ea) = when {
            suffix.isEmpty() || suffix == "_unobfuscated" -> 4 to 0
            suffix.startsWith("-rc-") || suffix.startsWith("-rc") ->
                3 to suffix.substringAfter("-rc").trimStart('-').toIntOrNull()
            suffix.startsWith("-pre-") || suffix.startsWith("-pre") ->
                2 to suffix.substringAfter("-pre").trimStart('-').toIntOrNull()
            suffix.startsWith("-snapshot-") ->
                1 to suffix.removePrefix("-snapshot-").toIntOrNull()
            else -> return null
        }
        val eaVersion = ea ?: return null
        return Release(major, minor, patch, rank, eaVersion)
    }

    private fun parseSnapshot(value: String): Snapshot? {
        val match = snapshotPattern.matchEntire(value) ?: return null
        return Snapshot(
            year = match.groupValues[1].toInt(),
            week = match.groupValues[2].toInt(),
            suffix = match.groupValues[3][0]
        )
    }

    private fun parseOld(value: String): Old? {
        val (rank, prefix) = when {
            value.startsWith("rd-") -> 0 to "rd-"
            value.startsWith("c") -> 1 to "c"
            value.startsWith("in-") -> 2 to "in-"
            value.startsWith("inf-") -> 3 to "inf-"
            value.startsWith("a") -> 4 to "a"
            value.startsWith("b") -> 5 to "b"
            else -> return null
        }
        val number = value.removePrefix(prefix)
        if (number.firstOrNull()?.isDigit() != true) return null
        return Old(rank, number)
    }

    private sealed interface FormalVersion : Comparable<FormalVersion>

    private data class Release(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val rank: Int,
        val eaVersion: Int
    ) : FormalVersion {
        override fun compareTo(other: FormalVersion): Int = when (other) {
            is Release -> compareValuesBy(
                this, other,
                Release::major, Release::minor, Release::patch, Release::rank, Release::eaVersion
            )
            is Snapshot -> -1
            is Old -> 1
        }
    }

    private data class Snapshot(val year: Int, val week: Int, val suffix: Char) : FormalVersion {
        override fun compareTo(other: FormalVersion): Int = when (other) {
            is Snapshot -> compareValuesBy(this, other, Snapshot::year, Snapshot::week, Snapshot::suffix)
            is Release -> 1
            is Old -> 1
        }
    }

    private data class Old(val rank: Int, val number: String) : FormalVersion {
        override fun compareTo(other: FormalVersion): Int = when (other) {
            is Old -> compareValues(rank, other.rank).takeIf { it != 0 }
                ?: compareNatural(number, other.number)
            else -> -1
        }
    }

    private fun compareNatural(a: String, b: String): Int {
        val tokenPattern = Regex("\\d+|\\D+")
        val aTokens = tokenPattern.findAll(a).map { it.value }.toList()
        val bTokens = tokenPattern.findAll(b).map { it.value }.toList()
        for (index in 0 until minOf(aTokens.size, bTokens.size)) {
            val left = aTokens[index]
            val right = bTokens[index]
            val leftNumber = left.toLongOrNull()
            val rightNumber = right.toLongOrNull()
            val result = if (leftNumber != null && rightNumber != null) {
                leftNumber.compareTo(rightNumber)
            } else {
                left.compareTo(right)
            }
            if (result != 0) return result
        }
        return aTokens.size.compareTo(bTokens.size)
    }
}
