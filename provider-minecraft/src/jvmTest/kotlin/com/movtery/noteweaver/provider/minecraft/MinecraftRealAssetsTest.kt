// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft


import com.movtery.noteweaver.format.NbsInstrument
import com.movtery.noteweaver.sound.SoundRequest
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** 仅由 realAssetsTest 显式运行，默认 test/build 不执行。 */
class MinecraftRealAssetsTest {

    @Test
    fun `real game directory resolves existing vanilla sounds`() = runTest {
        val gameHome = File(System.getProperty("noteweaver.minecraft.gameHome").orEmpty())
        assumeTrue(
            "Provide -Pnoteweaver.minecraft.gameHome=<game directory>",
            File(gameHome, "assets/indexes").isDirectory
        )
        val provider = MinecraftSoundProvider(MinecraftSoundProviderConfig(gameHome.absolutePath.toPath()))
        val indexes = provider.listTaggedIndexes()
        assumeTrue("No valid asset indexes", indexes.isNotEmpty())

        val resolution = provider.resolve(SoundRequest(NbsInstrument.entries.toSet(), emptyList()))

        assertTrue("No vanilla sounds resolved", resolution.sounds.isNotEmpty())
        assertTrue(resolution.sounds.all { FileSystem.SYSTEM.metadataOrNull(it.file)?.isRegularFile == true })
        assertTrue("Missing vanilla instruments: ${resolution.missing}", resolution.missing.isEmpty())
    }
}
