// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft

import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertTrue
import org.junit.Test

class AssetVersionComparatorTest {

    @Test
    fun `numeric indexes and formal releases take priority over aliases`() {
        val versions = listOf("legacy", "1.7", "1.12", "1.21", "36", "17")

        val sorted = versions.sortedWith(AssetVersionComparator::compareDescending)

        assertEquals(listOf("36", "17", "1.21", "1.12", "1.7", "legacy"), sorted)
    }

    @Test
    fun `release candidates and pre releases sort below the final release`() {
        assertTrue(AssetVersionComparator.compareDescending("1.21", "1.21-rc1") < 0)
        assertTrue(AssetVersionComparator.compareDescending("1.21-rc1", "1.21-pre1") < 0)
        assertTrue(AssetVersionComparator.compareDescending("1.21.1", "1.21") < 0)
    }

    @Test
    fun `snapshots and old versions have deterministic ordering`() {
        assertTrue(AssetVersionComparator.compareDescending("24w14a", "23w14a") < 0)
        assertTrue(AssetVersionComparator.compareDescending("24w14b", "24w14a") < 0)
        assertTrue(AssetVersionComparator.compareDescending("b1.7.3", "a1.2.6") < 0)
        assertTrue(AssetVersionComparator.compareDescending("1.12", "b1.7.3") < 0)
    }
}
