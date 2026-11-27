// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.movtery.noteweaver.provider.minecraft


import com.movtery.noteweaver.format.NbsCustomInstrument
import com.movtery.noteweaver.format.NbsInstrument
import com.movtery.noteweaver.sound.SoundRequest
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

class MinecraftSoundProviderTest {
    private lateinit var gameHome: File
    private lateinit var assetsDir: File

    @Before
    fun setUp() {
        gameHome = File(System.getProperty("java.io.tmpdir"), "nbs-provider-test-${System.nanoTime()}")
        assetsDir = File(gameHome, "assets")
        File(assetsDir, "indexes").mkdirs()
    }

    @After
    fun tearDown() {
        gameHome.deleteRecursively()
    }

    @Test
    fun `resolves instruments degrading from high to low version`() = runTest {
        writeIndex("1.21", mapOf("minecraft/sounds/note/harp.ogg" to "aa11"))
        writeIndex("1.12", mapOf("minecraft/sounds/note/bass.ogg" to "cc33"))
        writeObject("aa11")
        writeObject("cc33")

        val resolution = provider().resolveDetailed(
            SoundRequest(setOf(NbsInstrument.HARP, NbsInstrument.BASS), emptyList())
        )

        assertTrue(resolution.missing.isEmpty())
        assertEquals("1.21", resolution.sounds.first { it.instrument == 0 }.versionId)
        assertEquals("1.12", resolution.sounds.first { it.instrument == 1 }.versionId)
    }

    @Test
    fun `pinned version restricts resolution and is exposed through config flow`() = runTest {
        writeIndex("1.21", mapOf("minecraft/sounds/note/harp.ogg" to "aa11"))
        writeIndex("1.12", mapOf("minecraft/sounds/note/harp.ogg" to "bb22"))
        writeObject("aa11")
        writeObject("bb22")
        val provider = provider()

        provider.setPinnedVersion("1.12")
        val resolution = provider.resolve(
            SoundRequest(setOf(NbsInstrument.HARP), emptyList())
        )

        assertEquals("1.12", provider.config.value.pinnedVersion)
        assertTrue(resolution.missing.isEmpty())
        assertEquals("bb22", resolution.sounds.single().file.name)
    }

    @Test
    fun `pinned nonexistent version resolves nothing`() = runTest {
        writeIndex("1.21", mapOf("minecraft/sounds/note/harp.ogg" to "aa11"))
        writeObject("aa11")
        val provider = provider(pinnedVersion = "9.99")

        val resolution = provider.resolveDetailed(
            SoundRequest(setOf(NbsInstrument.HARP), emptyList())
        )

        assertTrue(resolution.sounds.isEmpty())
        assertEquals(setOf(NbsInstrument.HARP.id), resolution.missing)
    }

    @Test
    fun `missing object file falls back to older index`() = runTest {
        writeIndex(
            "1.21",
            mapOf(
                "minecraft/sounds/note/bass.ogg" to "ee55",
                "minecraft/sounds/note/harp.ogg" to "aa11"
            )
        )
        writeIndex("1.12", mapOf("minecraft/sounds/note/bass.ogg" to "ff66"))
        writeObject("aa11")
        writeObject("ff66")

        val resolution = provider().resolveDetailed(
            SoundRequest(
                setOf(NbsInstrument.BASS, NbsInstrument.HARP, NbsInstrument.GUITAR),
                emptyList()
            )
        )

        assertEquals("1.12", resolution.sounds.first { it.instrument == 1 }.versionId)
        assertEquals("1.21", resolution.sounds.first { it.instrument == 0 }.versionId)
        assertEquals(setOf(NbsInstrument.GUITAR.id), resolution.missing)
    }

    @Test
    fun `indexes are sorted from high to low version`() = runTest {
        writeIndex("legacy", emptyMap(), virtual = true)
        writeIndex("1.7", emptyMap())
        writeIndex("1.12", emptyMap())
        writeIndex("1.21", emptyMap())
        writeIndex("36", emptyMap())
        writeIndex("17", emptyMap())

        val versions = provider().listTaggedIndexes().map { it.versionId }

        assertEquals(listOf("36", "17", "1.21", "1.12", "1.7", "legacy"), versions)
    }

    @Test
    fun `virtual index keys are matched without minecraft prefix`() = runTest {
        writeIndex("legacy", mapOf("sounds/note/harp.ogg" to "dd44"), virtual = true)
        writeVirtualFile("sounds/note/harp.ogg")

        val resolution = provider().resolveDetailed(
            SoundRequest(setOf(NbsInstrument.HARP), emptyList())
        )

        assertTrue(resolution.missing.isEmpty())
        val harp = resolution.sounds.single()
        assertEquals("legacy", harp.versionId)
        assertEquals("sounds/note/harp.ogg", harp.assetKey)
        assertEquals(File(assetsDir, "sounds/note/harp.ogg").canonicalFile.absolutePath.toPath(), harp.file)
    }

    @Test
    fun `custom instruments resolve through sounds json and paths`() = runTest {
        writeIndex(
            "36",
            mapOf(
                "minecraft/sounds.json" to "aa11",
                "minecraft/sounds/portal/trigger.ogg" to "bb22",
                "minecraft/sounds/note/harp.ogg" to "cc33"
            )
        )
        writeIndex(
            "1.12",
            mapOf(
                "minecraft/sounds.json" to "dd44",
                "minecraft/sounds/random/orb.ogg" to "ee55",
                "minecraft/sounds/dig/sand1.ogg" to "ff66"
            )
        )
        writeTextObject("aa11", """{"block.portal.trigger":{"sounds":["portal/trigger"]}}""")
        writeObject("bb22")
        writeObject("cc33")
        writeTextObject("dd44", """{"entity.experience_orb.pickup":{"sounds":["random/orb"]}}""")
        writeObject("ee55")
        writeObject("ff66")
        val customs = listOf(
            NbsCustomInstrument(0, "entity.experience_orb.pickup", "Custom/entity.experience_orb.pickup.ogg", 45, 1),
            NbsCustomInstrument(1, "block.portal.trigger", "Custom/block.portal.trigger.ogg", 45, 1),
            NbsCustomInstrument(2, "Sand", "minecraft/dig/sand1.ogg", 45, 1),
            NbsCustomInstrument(3, "Stone", "", 45, 1)
        )

        val resolution = provider().resolveDetailed(
            SoundRequest(setOf(NbsInstrument.HARP), customs)
        )

        assertEquals("minecraft/sounds/random/orb.ogg", customSound(resolution, 0).assetKey)
        assertEquals("1.12", customSound(resolution, 0).versionId)
        assertEquals("36", customSound(resolution, 1).versionId)
        assertEquals("minecraft/sounds/dig/sand1.ogg", customSound(resolution, 2).assetKey)
        assertTrue(resolution.sounds.none { it.instrument == NbsInstrument.VANILLA_COUNT + 3 })
        assertFalse(resolution.missing.contains(NbsInstrument.VANILLA_COUNT + 3))
    }

    @Test
    fun `custom instrument with namespaced event name resolves`() = runTest {
        writeIndex(
            "36",
            mapOf(
                "minecraft/sounds.json" to "aa11",
                "minecraft/sounds/portal/trigger.ogg" to "bb22"
            )
        )
        writeTextObject("aa11", """{"block.portal.trigger":{"sounds":["portal/trigger"]}}""")
        writeObject("bb22")

        val resolution = provider().resolveDetailed(
            SoundRequest(
                emptySet(),
                listOf(NbsCustomInstrument(0, "minecraft:block.portal.trigger", "Custom/block.portal.trigger.ogg", 45, 1))
            )
        )

        assertEquals("minecraft/sounds/portal/trigger.ogg", customSound(resolution, 0).assetKey)
    }

    @Test
    fun `custom instrument falls back to older index for renamed event`() = runTest {
        writeIndex(
            "36",
            mapOf(
                "minecraft/sounds.json" to "aa11",
                "minecraft/sounds/entity/firework_rocket/blast_far.ogg" to "bb22"
            )
        )
        writeIndex(
            "1.12",
            mapOf(
                "minecraft/sounds.json" to "cc33",
                "minecraft/sounds/fireworks/blast_far1.ogg" to "dd44"
            )
        )
        writeTextObject("aa11", """{"entity.firework_rocket.blast_far":{"sounds":["entity/firework_rocket/blast_far"]}}""")
        writeObject("bb22")
        writeTextObject("cc33", """{"entity.firework.blast_far":{"sounds":["fireworks/blast_far1"]}}""")
        writeObject("dd44")

        val resolution = provider().resolveDetailed(
            SoundRequest(
                emptySet(),
                listOf(NbsCustomInstrument(0, "entity.firework.blast_far", "Custom/entity.firework.blast_far.ogg", 45, 1))
            )
        )

        assertEquals("1.12", customSound(resolution, 0).versionId)
        assertEquals("minecraft/sounds/fireworks/blast_far1.ogg", customSound(resolution, 0).assetKey)
    }

    @Test
    fun `sounds json accepts string object optional and wav declarations`() = runTest {
        writeIndex(
            "36",
            mapOf(
                "minecraft/sounds.json" to "aa11",
                "minecraft/sounds/random/single.ogg" to "bb22",
                "minecraft/sounds/random/object.ogg" to "cc33",
                "minecraft/sounds/random/namespaced.ogg" to "dd44",
                "minecraft/sounds/custom/sound.wav" to "ee55"
            )
        )
        writeTextObject(
            "aa11",
            """{"event.single":{"sounds":"random/single"},"event.object":{"sounds":[{"name":"?random/object"}]},"event.namespaced":{"sounds":[{"name":"minecraft:random/namespaced"}]},"event.wave":{"sounds":"custom/sound.wav"}}"""
        )
        listOf("bb22", "cc33", "dd44", "ee55").forEach(::writeObject)
        val customs = listOf(
            NbsCustomInstrument(0, "event.single", "", 45, 1),
            NbsCustomInstrument(1, "event.object", "", 45, 1),
            NbsCustomInstrument(2, "event.namespaced", "", 45, 1),
            NbsCustomInstrument(3, "event.wave", "", 45, 1)
        )

        val resolution = provider().resolveDetailed(SoundRequest(emptySet(), customs))

        assertEquals("minecraft/sounds/random/single.ogg", customSound(resolution, 0).assetKey)
        assertEquals("minecraft/sounds/random/object.ogg", customSound(resolution, 1).assetKey)
        assertEquals("minecraft/sounds/random/namespaced.ogg", customSound(resolution, 2).assetKey)
        assertEquals("minecraft/sounds/custom/sound.wav", customSound(resolution, 3).assetKey)
    }

    @Test
    fun `vanilla virtual layout resolves from original launcher directory`() = runTest {
        writeIndex("legacy", mapOf("sounds/note/harp.ogg" to "dd44"), virtual = true)
        File(assetsDir, "virtual/legacy/sounds/note/harp.ogg").apply {
            parentFile.mkdirs()
            writeText("ogg")
        }

        val resolution = provider().resolveDetailed(
            SoundRequest(setOf(NbsInstrument.HARP), emptyList())
        )

        assertTrue(resolution.missing.isEmpty())
        assertEquals(
            File(assetsDir, "virtual/legacy/sounds/note/harp.ogg").canonicalFile.absolutePath.toPath(),
            resolution.sounds.single().file
        )
    }

    @Test
    fun `map to resources index resolves legacy resources layout`() = runTest {
        writeIndex(
            "legacy",
            mapOf("sounds/note/harp.ogg" to "unused"),
            mapToResources = true
        )
        val expected = File(gameHome, "resources/sounds/note/harp.ogg").apply {
            parentFile.mkdirs()
            writeText("ogg")
        }

        val resolution = provider(pinnedVersion = "legacy").resolveDetailed(
            SoundRequest(setOf(NbsInstrument.HARP), emptyList())
        )

        assertTrue(resolution.missing.isEmpty())
        assertEquals(expected.canonicalFile.absolutePath.toPath(), resolution.sounds.single().file)
    }

    @Test
    fun `direct custom wav and namespaced sound paths are preserved`() = runTest {
        writeIndex(
            "36",
            mapOf(
                "minecraft/sounds/custom/sound.wav" to "aa11",
                "minecraft/sounds/random/orb.ogg" to "bb22"
            )
        )
        writeObject("aa11")
        writeObject("bb22")
        val customs = listOf(
            NbsCustomInstrument(0, "Wave", "custom/sound.wav", 45, 1),
            NbsCustomInstrument(1, "Orb", "minecraft:sounds/random/orb.ogg", 45, 1)
        )

        val resolution = provider().resolveDetailed(SoundRequest(emptySet(), customs))

        assertEquals("minecraft/sounds/custom/sound.wav", customSound(resolution, 0).assetKey)
        assertEquals("minecraft/sounds/random/orb.ogg", customSound(resolution, 1).assetKey)
        assertTrue(resolution.missing.isEmpty())
    }

    @Test
    fun `sounds json event aliases recurse and cycles terminate`() = runTest {
        writeIndex(
            "36",
            mapOf(
                "minecraft/sounds.json" to "aa11",
                "minecraft/sounds/random/orb.ogg" to "bb22"
            )
        )
        writeTextObject(
            "aa11",
            """{"alias":{"sounds":[{"name":"actual.event","type":"event"}]},"actual.event":{"sounds":["random/orb"]},"cycle.a":{"sounds":[{"name":"cycle.b","type":"event"}]},"cycle.b":{"sounds":[{"name":"cycle.a","type":"event"}]}}"""
        )
        writeObject("bb22")
        val customs = listOf(
            NbsCustomInstrument(0, "alias", "", 45, 1),
            NbsCustomInstrument(1, "cycle.a", "cycle.a.ogg", 45, 1)
        )

        val resolution = provider().resolveDetailed(SoundRequest(emptySet(), customs))

        assertEquals("minecraft/sounds/random/orb.ogg", customSound(resolution, 0).assetKey)
        assertEquals(setOf(NbsInstrument.VANILLA_COUNT + 1), resolution.missing)
    }

    @Test
    fun `virtual sounds json without namespace prefix resolves custom events`() = runTest {
        writeIndex(
            "legacy",
            mapOf(
                "sounds.json" to "aa11",
                "sounds/random/orb.ogg" to "bb22"
            ),
            virtual = true
        )
        writeVirtualFile("sounds/random/orb.ogg")
        File(assetsDir, "sounds.json").writeText(
            """{"entity.experience_orb.pickup":{"sounds":["random/orb"]}}"""
        )
        val custom = NbsCustomInstrument(0, "entity.experience_orb.pickup", "", 45, 1)

        val resolution = provider().resolveDetailed(SoundRequest(emptySet(), listOf(custom)))

        assertEquals("sounds/random/orb.ogg", customSound(resolution, 0).assetKey)
        assertTrue(resolution.missing.isEmpty())
    }

    @Test
    fun `invalid hash falls back instead of aborting older indexes`() = runTest {
        File(assetsDir, "indexes/1.21.json").writeText(
            """{"objects":{"minecraft/sounds/note/harp.ogg":{"hash":null,"size":1}}}"""
        )
        writeIndex("1.12", mapOf("minecraft/sounds/note/harp.ogg" to "aa11"))
        writeObject("aa11")

        val resolution = provider().resolveDetailed(
            SoundRequest(setOf(NbsInstrument.HARP), emptyList())
        )

        assertEquals("1.12", resolution.sounds.single().versionId)
        assertTrue(resolution.missing.isEmpty())
    }

    @Test
    fun `changed sounds json file invalidates its own cache`() = runTest {
        writeIndex(
            "36",
            mapOf(
                "minecraft/sounds.json" to "aa11",
                "minecraft/sounds/random/one.ogg" to "bb22",
                "minecraft/sounds/random/two.ogg" to "cc33"
            )
        )
        writeObject("bb22")
        writeObject("cc33")
        writeTextObject("aa11", """{"event.custom":{"sounds":["random/one"]}}""")
        val provider = provider()
        val request = SoundRequest(
            emptySet(),
            listOf(NbsCustomInstrument(0, "event.custom", "", 45, 1))
        )
        assertEquals("bb22", provider.resolve(request).sounds.single().file.name)

        writeTextObject("aa11", """{"event.custom":{"sounds":["random/two"]}}""")
        File(assetsDir, "objects/aa/aa11").setLastModified(System.currentTimeMillis() + 2_000)

        assertEquals("cc33", provider.resolve(request).sounds.single().file.name)
    }

    @Test
    fun `invalid index is skipped without blocking older fallback`() = runTest {
        File(assetsDir, "indexes/1.21.json").writeText("{")
        writeIndex("1.12", mapOf("minecraft/sounds/note/harp.ogg" to "aa11"))
        writeObject("aa11")
        val provider = provider()

        assertEquals(listOf("1.12"), provider.listTaggedIndexes().map { it.versionId })
        val resolution = provider.resolveDetailed(
            SoundRequest(setOf(NbsInstrument.HARP), emptyList())
        )
        assertEquals("1.12", resolution.sounds.single().versionId)
    }

    @Test
    fun `changed index file invalidates cached resolution`() = runTest {
        val index = writeIndex("1.21", mapOf("minecraft/sounds/note/harp.ogg" to "aa11"))
        writeObject("aa11")
        writeObject("bb22")
        val provider = provider()
        val request = SoundRequest(setOf(NbsInstrument.HARP), emptyList())
        assertEquals("aa11", provider.resolve(request).sounds.single().file.name)

        writeIndex("1.21", mapOf("minecraft/sounds/note/harp.ogg" to "bb22"))
        index.setLastModified(index.lastModified() + 2_000)

        assertEquals("bb22", provider.resolve(request).sounds.single().file.name)
    }

    @Test
    fun `concurrent resolutions share caches safely`() = runTest {
        writeIndex("1.21", mapOf("minecraft/sounds/note/harp.ogg" to "aa11"))
        writeObject("aa11")
        val provider = MinecraftSoundProvider(MinecraftSoundProviderConfig(gameHome.absolutePath.toPath()))
        val request = SoundRequest(setOf(NbsInstrument.HARP), emptyList())

        val results = withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(10_000) {
                (0 until 8).map {
                    async { provider.resolve(request) }
                }.awaitAll()
            }
        }

        assertTrue(results.all { it.sounds.single().file.name == "aa11" && it.missing.isEmpty() })
    }

    @Test
    fun `resolve can be cancelled before dispatched io starts`() = runTest {
        writeIndex("1.21", mapOf("minecraft/sounds/note/harp.ogg" to "aa11"))
        writeObject("aa11")
        val provider = MinecraftSoundProvider(
            MinecraftSoundProviderConfig(gameHome.absolutePath.toPath()),
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            provider.resolve(SoundRequest(setOf(NbsInstrument.HARP), emptyList()))
        }

        job.cancelAndJoin()
        advanceUntilIdle()

        assertTrue(job.isCancelled)
    }

    private fun TestScope.provider(pinnedVersion: String? = null) = MinecraftSoundProvider(
        initialConfig = MinecraftSoundProviderConfig(gameHome.absolutePath.toPath(), pinnedVersion = pinnedVersion),
        ioDispatcher = UnconfinedTestDispatcher(testScheduler)
    )

    private fun customSound(resolution: MinecraftSoundResolution, customIndex: Int) =
        resolution.sounds.first { it.instrument == NbsInstrument.VANILLA_COUNT + customIndex }

    private fun writeIndex(
        name: String,
        objects: Map<String, String>,
        virtual: Boolean = false,
        mapToResources: Boolean = false
    ): File {
        val entries = objects.entries.joinToString(",") { (key, hash) ->
            """"$key":{"hash":"$hash","size":1}"""
        }
        return File(assetsDir, "indexes/$name.json").apply {
            writeText(
                """{"objects":{$entries},"virtual":$virtual,"map_to_resources":$mapToResources}"""
            )
        }
    }

    private fun writeObject(hash: String) = writeTextObject(hash, "ogg")

    private fun writeTextObject(hash: String, content: String) {
        File(assetsDir, "objects/${hash.take(2)}/$hash").apply {
            parentFile.mkdirs()
            writeText(content)
        }
    }

    private fun writeVirtualFile(key: String) {
        File(assetsDir, key).apply {
            parentFile.mkdirs()
            writeText("ogg")
        }
    }
}
