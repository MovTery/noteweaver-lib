// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.provider.minecraft

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okio.Path

/** 带版本标记的 Minecraft assets 索引。 */
data class TaggedAssetIndex(
    /** 索引文件名（去 .json 后缀），如 "17" 或 "1.20"。 */
    val versionId: String,
    /** 索引 JSON 文件。 */
    val file: Path,
    /** pre-1.6 virtual 索引使用原路径而非 objects/hash 布局。 */
    val virtual: Boolean,
    /** 资源 key → 对象信息。 */
    val objects: Map<String, AssetObjectInfo>,
    /** 旧版索引将资源按原路径写入 gameHome/resources。 */
    val mapToResources: Boolean = false
) {
    /** virtual 与 map_to_resources 都按原 key（不含 objects/hash）定位资源。 */
    internal fun usesOriginalPaths(): Boolean = virtual || mapToResources
}

/** 索引中单个资源对象的信息。 */
data class AssetObjectInfo(
    /** objects/hash 布局的 SHA1；virtual 布局的索引可能没有。 */
    val hash: String?,
    /** 文件字节数。 */
    val size: Long
)

@Serializable
internal data class AssetIndexJson(
    @SerialName("virtual") val virtual: Boolean = false,
    @SerialName("map_to_resources") val mapToResources: Boolean = false,
    @SerialName("objects") val objects: Map<String, AssetObjectInfoJson>? = null
)

@Serializable
internal data class AssetObjectInfoJson(
    @SerialName("hash") val hash: String? = null,
    @SerialName("size") val size: Long = 0L
)

/** 带索引来源信息的乐器音源定位结果，供 provider 诊断与测试使用。 */
internal data class MinecraftInstrumentSound(
    /** NBS 乐器槽位（0-15 原版、16+ 自定义）。 */
    val instrument: Int,
    /** 命中的索引键。 */
    val assetKey: String,
    /** 提供该音源的索引版本标记（去 .json 后缀）。 */
    val versionId: String,
    /** 实际音频文件。 */
    val file: Path
)

internal data class MinecraftSoundResolution(
    val sounds: List<MinecraftInstrumentSound>,
    val missing: Set<Int>
)
