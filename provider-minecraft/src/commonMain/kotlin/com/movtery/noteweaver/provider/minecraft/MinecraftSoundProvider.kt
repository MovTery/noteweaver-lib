// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft

import com.movtery.noteweaver.diagnostics.NoteWeaverLogger
import com.movtery.noteweaver.format.NbsCustomInstrument
import com.movtery.noteweaver.format.NbsInstrument
import com.movtery.noteweaver.sound.InstrumentSound
import com.movtery.noteweaver.sound.NbsSoundProvider
import com.movtery.noteweaver.sound.SoundRequest
import com.movtery.noteweaver.sound.SoundResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okio.Path

private const val TAG = "MinecraftSoundProvider"

/** sounds.json 内的单条声音声明；`type:"event"` 时 [name] 是另一个事件名而非文件。 */
private data class SoundDeclaration(
    val name: String,
    val isEvent: Boolean
)

/** provider 配置；游戏目录与 assets 布局描述，可随版本切换更新。 */
data class MinecraftSoundProviderConfig(
    /** 游戏主目录（.minecraft） */
    val gameHome: Path,
    /** assets 目录 */
    val assetsDirectory: Path = gameHome / "assets",
    /** 指定索引文件名（去 .json）；null 表示按版本自动降级。 */
    val pinnedVersion: String? = null
)

/**
 * 从 Minecraft assets 索引解析 NBS 音源。
 *
 * 支持三种资源布局：
 * - 现代 objects/hash（`assets/objects/<hash 前 2 位>/<hash>`）；
 * - pre-1.6 virtual 原路径（展开在 assets/ 下或 `assets/virtual/<版本>/`）；
 * - `map_to_resources` 旧布局（`gameHome/resources/<key>`，对应启动器下载器写入位置）。
 */
class MinecraftSoundProvider(
    initialConfig: MinecraftSoundProviderConfig,
    private val ioDispatcher: CoroutineDispatcher = providerIODispatcher,
    private val logger: NoteWeaverLogger = NoteWeaverLogger.NOOP
) : NbsSoundProvider {
    private val indexJson = Json { ignoreUnknownKeys = true }
    private val cacheMutex = Mutex()
    private val indexCache = HashMap<String, TaggedAssetIndex>()
    private val soundsJsonCache = HashMap<String, Map<String, List<SoundDeclaration>>>()

    private val _config = MutableStateFlow(initialConfig)
    /** 当前配置 */
    val config: StateFlow<MinecraftSoundProviderConfig> = _config.asStateFlow()

    /** 整体替换配置 */
    fun updateConfig(config: MinecraftSoundProviderConfig) {
        _config.value = config
    }

    /** 只切换固定索引版本；null 恢复自动降级 */
    fun setPinnedVersion(versionId: String?) {
        _config.update { it.copy(pinnedVersion = versionId) }
    }

    /** 列出当前 assets 目录中的有效索引，按优先级从高到低排序。 */
    suspend fun listTaggedIndexes(): List<TaggedAssetIndex> = withContext(ioDispatcher) {
        listIndexFiles(_config.value.assetsDirectory).mapNotNull { (_, file) ->
            taggedIndexFor(file)
        }
    }

    /** 解析请求音源；失败槽位进入 [SoundResolution.missing] */
    override suspend fun resolve(request: SoundRequest): SoundResolution {
        val detailed = resolveDetailed(request)
        return SoundResolution(
            sounds = detailed.sounds.map { InstrumentSound(it.instrument, it.file) },
            missing = detailed.missing
        )
    }

    internal suspend fun resolveDetailed(request: SoundRequest): MinecraftSoundResolution =
        withContext(ioDispatcher) {
            val config = _config.value
            val assetsDir = config.assetsDirectory
            val resourcesDir = config.gameHome / "resources"
            val indexFiles = listIndexFiles(assetsDir).let { all ->
                config.pinnedVersion?.let { pinned -> all.filter { it.first == pinned } } ?: all
            }
            val pendingVanilla = request.instruments.toMutableSet()
            val pendingCustom = request.customInstruments.toMutableList()
            val sounds = ArrayList<MinecraftInstrumentSound>(
                pendingVanilla.size + pendingCustom.size
            )

            for ((_, indexFile) in indexFiles) {
                currentCoroutineContext().ensureActive()
                if (pendingVanilla.isEmpty() && pendingCustom.isEmpty()) break
                // 索引按需解析：找到全部待解析音源即停，不提前解析所有版本的索引
                val tagged = taggedIndexFor(indexFile) ?: continue

                val vanillaIterator = pendingVanilla.iterator()
                while (vanillaIterator.hasNext()) {
                    val instrument = vanillaIterator.next()
                    val found = locateVanillaInIndex(instrument, tagged, assetsDir, resourcesDir)
                    if (found != null) {
                        sounds += found
                        vanillaIterator.remove()
                    }
                }

                val soundsJson = if (pendingCustom.isNotEmpty()) {
                    soundsJsonFor(tagged, assetsDir, resourcesDir)
                } else {
                    emptyMap()
                }
                val customIterator = pendingCustom.iterator()
                while (customIterator.hasNext()) {
                    val custom = customIterator.next()
                    val found = locateCustomInIndex(custom, tagged, assetsDir, resourcesDir, soundsJson)
                    if (found != null) {
                        sounds += found
                        customIterator.remove()
                    }
                }
            }

            for (instrument in pendingVanilla) {
                logger.warning(TAG, "missing sound for ${instrument.soundName}")
            }
            for (custom in pendingCustom) {
                if (custom.file.isBlank()) {
                    logger.info(
                        TAG,
                        "custom[${custom.index}] '${custom.name}' has no file declared, silent by design"
                    )
                } else {
                    logger.warning(
                        TAG,
                        "missing sound for custom[${custom.index}] '${custom.name}' (${custom.file})"
                    )
                }
            }
            val missing = pendingVanilla.mapTo(HashSet(), NbsInstrument::id) +
                pendingCustom.filter { it.file.isNotBlank() }
                    .map { NbsInstrument.VANILLA_COUNT + it.index }
            MinecraftSoundResolution(sounds, missing)
        }

    /** 列出 assets/indexes 下的索引文件，按版本从新到旧排序；不解析文件内容 */
    private suspend fun listIndexFiles(assetsDir: Path): List<Pair<String, Path>> {
        val indexesDir = assetsDir / "indexes"
        val files = try {
            providerFileSystem.list(indexesDir)
                .filter { it.name.endsWith(".json", ignoreCase = true) }
        } catch (_: Exception) {
            logger.warning(TAG, "index dir missing or unreadable: $indexesDir")
            emptyList()
        }
        return files
            .map { it.name.removeSuffix(".json") to it }
            .sortedWith { (a, _), (b, _) -> AssetVersionComparator.compareDescending(a, b) }
    }

    /** 解析单个索引；带缓存，解析失败返回 null */
    private suspend fun taggedIndexFor(file: Path): TaggedAssetIndex? {
        currentCoroutineContext().ensureActive()
        val cacheKey = file.cacheKey()
        val cached = cacheMutex.withLock { indexCache[cacheKey] }
        return cached ?: parseIndex(file)?.also { index ->
            cacheMutex.withLock { indexCache[cacheKey] = index }
        }
    }

    private fun parseIndex(file: Path): TaggedAssetIndex? = try {
        val json = providerFileSystem.read(file) { readUtf8() }
        val index = indexJson.decodeFromString<AssetIndexJson>(json)
        TaggedAssetIndex(
            versionId = file.name.removeSuffix(".json"),
            file = file,
            virtual = index.virtual,
            mapToResources = index.mapToResources,
            objects = index.objects.orEmpty().mapValues { (_, info) ->
                AssetObjectInfo(info.hash, info.size)
            }
        )
    } catch (e: Exception) {
        logger.warning(TAG, "failed to parse index ${file.name}: ${e.message}")
        null
    }

    private fun locateVanillaInIndex(
        instrument: NbsInstrument,
        tagged: TaggedAssetIndex,
        assetsDir: Path,
        resourcesDir: Path
    ): MinecraftInstrumentSound? {
        val keys = VanillaInstrumentAssets.keys(instrument)
        val candidates = if (tagged.usesOriginalPaths()) {
            keys + keys.map { it.removePrefix("minecraft/") }
        } else {
            keys
        }
        for (key in candidates) {
            val info = tagged.objects[key] ?: continue
            val file = locateObject(tagged, assetsDir, resourcesDir, key, info) ?: continue
            return MinecraftInstrumentSound(instrument.id, key, tagged.versionId, file)
        }
        return null
    }

    /**
     * 在单个索引内查找自定义乐器音源：先按名称/文件声明提取事件名查 sounds.json，
     * 再按声明文件路径规范化候选键；原路径布局追加去 `minecraft/` 前缀的候选。
     */
    private fun locateCustomInIndex(
        custom: NbsCustomInstrument,
        tagged: TaggedAssetIndex,
        assetsDir: Path,
        resourcesDir: Path,
        soundsJson: Map<String, List<SoundDeclaration>>
    ): MinecraftInstrumentSound? {
        val candidates = ArrayList<String>()
        listOfNotNull(eventNameOf(custom.name), eventNameOf(custom.file))
            .distinct()
            .forEach { event ->
                candidates += resolveSoundFiles(event, soundsJson).map { name ->
                    "minecraft/sounds/$name"
                }
            }
        candidates += customCandidates(custom.file)
        if (tagged.usesOriginalPaths()) {
            candidates += candidates.map { it.removePrefix("minecraft/") }
        }
        for (key in candidates.distinct()) {
            val info = tagged.objects[key] ?: continue
            val file = locateObject(tagged, assetsDir, resourcesDir, key, info) ?: continue
            return MinecraftInstrumentSound(
                NbsInstrument.VANILLA_COUNT + custom.index,
                key,
                tagged.versionId,
                file
            )
        }
        return null
    }

    /**
     * 递归解析事件对应的声音文件列表；`type:"event"` 的声明指向另一事件，
     * [visited] 终止别名循环，坏链返回空列表。
     */
    private fun resolveSoundFiles(
        event: String,
        soundsJson: Map<String, List<SoundDeclaration>>,
        visited: MutableSet<String> = mutableSetOf()
    ): List<String> {
        if (!visited.add(event)) return emptyList()
        return soundsJson[event].orEmpty().flatMap { declaration ->
            if (declaration.isEvent) {
                val target = declaration.name.removePrefix("?").substringAfter(':')
                resolveSoundFiles(target, soundsJson, visited)
            } else {
                val normalized = declaration.name.removePrefix("?").removePrefix("minecraft:")
                listOf(
                    if (normalized.endsWith(".ogg") || normalized.endsWith(".wav")) {
                        normalized
                    } else {
                        "$normalized.ogg"
                    }
                )
            }
        }
    }

    /** 从名称/文件声明中提取声音事件名（去路径、扩展名与命名空间前缀）。 */
    private fun eventNameOf(declaration: String): String? {
        val normalized = declaration.lowercase().replace('\\', '/')
            .substringAfterLast('/')
            .removeSuffix(".ogg")
            .removeSuffix(".wav")
            .substringAfter(':')
        return normalized.takeIf { it.isNotEmpty() }
    }

    /**
     * 自定义乐器声明的文件按 Minecraft 路径规范化出候选键。
     * 支持 `minecraft:`/`minecraft/`/`sounds/`/`sound/`/`./` 前缀与原始
     * .ogg/.wav 扩展名保留；候选依次为直接路径、note/、note_block/ 兜底。
     */
    private fun customCandidates(file: String): List<String> {
        var path = file.lowercase().replace('\\', '/')
        if (path.startsWith("minecraft:")) path = path.removePrefix("minecraft:")
        if (path.startsWith("./")) path = path.removePrefix("./")
        if (path.startsWith("minecraft/")) path = path.removePrefix("minecraft/")
        for (prefix in listOf("sounds/", "sound/")) {
            if (path.startsWith(prefix)) {
                path = path.removePrefix(prefix)
                break
            }
        }
        if (path.isEmpty()) return emptyList()
        val direct = if (path.endsWith(".ogg") || path.endsWith(".wav")) path else "$path.ogg"
        val base = direct.substringAfterLast('/')
        return listOf(
            "minecraft/sounds/$direct",
            "minecraft/sounds/note/$base",
            "minecraft/sounds/block/note_block/$base"
        ).distinct()
    }

    /**
     * 解析索引自带的 sounds.json 并缓存：支持字符串、列表与对象声明，
     * `?` 前缀（随机选择标记）剥离，`type:"event"` 保留为别名声明。
     * 原路径布局同时尝试无前缀 `sounds.json`。解析失败只记录并返回空表。
     */
    private suspend fun soundsJsonFor(
        tagged: TaggedAssetIndex,
        assetsDir: Path,
        resourcesDir: Path
    ): Map<String, List<SoundDeclaration>> {
        val keys = if (tagged.usesOriginalPaths()) {
            listOf("minecraft/sounds.json", "sounds.json")
        } else {
            listOf("minecraft/sounds.json")
        }
        val source = keys.firstNotNullOfOrNull { key ->
            val info = tagged.objects[key] ?: return@firstNotNullOfOrNull null
            locateObject(tagged, assetsDir, resourcesDir, key, info)?.let { key to it }
        } ?: return emptyMap()
        val file = source.second
        val cacheKey = "${tagged.file.cacheKey()}:${file.cacheKey()}"
        cacheMutex.withLock { soundsJsonCache[cacheKey] }?.let { return it }
        currentCoroutineContext().ensureActive()
        val result = try {
            val json = providerFileSystem.read(file) { readUtf8() }
            val root = Json.parseToJsonElement(json).jsonObject
            val events = HashMap<String, List<SoundDeclaration>>()
            root.forEach { (event, definition) ->
                if (definition !is JsonObject) return@forEach
                val soundEntries = when (val entries = definition["sounds"]) {
                    is JsonArray -> entries
                    // 单字符串声明等价于只含一条的数组
                    is JsonPrimitive -> if (entries.isString) listOf(entries) else null
                    else -> null
                } ?: return@forEach
                val declarations = soundEntries.mapNotNull { entry ->
                    when (entry) {
                        is JsonPrimitive ->
                            if (entry.isString) {
                                SoundDeclaration(entry.content.removePrefix("?"), isEvent = false)
                            } else {
                                null
                            }
                        is JsonObject -> (entry["name"] as? JsonPrimitive)?.takeIf { it.isString }
                            ?.content?.let { name ->
                                SoundDeclaration(
                                    name = name.removePrefix("?"),
                                    isEvent = (entry["type"] as? JsonPrimitive)?.content == "event"
                                )
                            }
                        else -> null
                    }
                }
                if (declarations.isNotEmpty()) events[event] = declarations
            }
            events
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warning(TAG, "failed to parse sounds.json of ${tagged.versionId}: ${e.message}")
            emptyMap()
        }
        if (result.isNotEmpty()) {
            cacheMutex.withLock { soundsJsonCache[cacheKey] = result }
        }
        return result
    }

    /**
     * 按索引布局定位资源文件：map_to_resources 在 `gameHome/resources` 下按原键查找，
     * virtual 在 assets 展开目录（含 `virtual/<版本>/`）下查找，
     * 其余为 objects/hash。所有候选做 canonical 路径包含校验，
     * hash 非法（过短或含非字母数字）时该索引不可用。
     */
    private fun locateObject(
        tagged: TaggedAssetIndex,
        assetsDir: Path,
        resourcesDir: Path,
        key: String,
        info: AssetObjectInfo
    ): Path? {
        val (root, files) = when {
            tagged.mapToResources -> {
                val strippedKey = key.removePrefix("minecraft/")
                resourcesDir to sequenceOf(
                    resourcesDir / strippedKey,
                    resourcesDir / key
                )
            }
            tagged.virtual -> {
                val strippedKey = key.removePrefix("minecraft/")
                assetsDir to sequenceOf(
                    assetsDir / strippedKey,
                    assetsDir / key,
                    assetsDir / "virtual" / tagged.versionId / strippedKey
                )
            }
            else -> {
                val hash = info.hash?.takeIf {
                    it.length >= 2 && it.all(Char::isLetterOrDigit)
                } ?: return null
                assetsDir to sequenceOf(
                    assetsDir / "objects" / hash.substring(0, 2) / hash
                )
            }
        }
        val canonicalRoot = root.canonicalPath()
        return files.map { it.canonicalPath() }.firstOrNull { file ->
            providerFileSystem.metadataOrNull(file)?.isRegularFile == true &&
                file.isWithin(canonicalRoot)
        }
    }

    private fun Path.isWithin(root: Path): Boolean {
        if (this.root != root.root) return false
        val rootSegments = root.segments
        if (segments.size < rootSegments.size) return false
        return segments.subList(0, rootSegments.size) == rootSegments
    }

    private fun Path.cacheKey(): String {
        val metadata = providerFileSystem.metadataOrNull(this)
        return "$this:${metadata?.lastModifiedAtMillis}:${metadata?.size}"
    }
}
