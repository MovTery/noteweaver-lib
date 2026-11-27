// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.format

import com.movtery.noteweaver.io.systemFileSystem
import okio.Path

/** 谱面解析失败（文件截断或结构非法）时抛出 */
class NbsFormatException(message: String) : Exception(message)

/**
 * NBS 谱面解析器，覆盖旧格式与 v1~v5
 *
 * 字节级布局参考 [OpenNBS 规范](https://noteblock.studio/nbs) 与 [NoteBlockAPI](https://github.com/koca2000/NoteBlockAPI/blob/master/src/main/java/com/xxmicloxx/NoteBlockAPI/utils/NBSDecoder.java) 参考实现
 */
object NbsParser {

    /** 读取并解析整个谱面文件；IO 失败或格式非法时抛出异常。 */
    fun parse(file: Path): NbsSong =
        parse(systemFileSystem.read(file) { readByteArray() })

    /** 解析 NBS 字节流；文件截断或结构非法时抛出 [NbsFormatException]。 */
    fun parse(bytes: ByteArray): NbsSong {
        val reader = Reader(bytes)

        var version = 0
        var firstCustomInstrument = NbsInstrument.LEGACY_CUSTOM_INSTRUMENT_FIRST_INDEX
        val firstLength = reader.readShort()
        if (firstLength == 0) {
            // 新格式
            // 首个 short 恒为 0，随后是版本号与自定义乐器起始槽位
            version = reader.readUnsignedByte()
            if (version !in 1..5) throw NbsFormatException("Unsupported NBS version $version")
            firstCustomInstrument = reader.readUnsignedByte()
            // v3+ 重新出现的头部长度字段，NBS 读取时同样忽略（其值为最后一个音符的 tick 下标）
            if (version >= 3) reader.readShort()
        }

        // 旧格式
        // firstLength 即头部长度（同为最后音符 tick 下标语义），忽略
        val layerCount = reader.readShort()
        val title = reader.readString()
        val author = reader.readString().ifEmpty { null }
        val originalAuthor = reader.readString().ifEmpty { null }
        val description = reader.readString().ifEmpty { null }
        val tempo = reader.readShort() / 100f
        reader.readByte()   // auto-save 开关（已废弃）
        reader.readByte()   // auto-save 时长
        reader.readByte()   // 拍号 x/4
        reader.readInt()    // 项目耗时（分钟）
        reader.readInt()    // 左键点击数
        reader.readInt()    // 右键点击数
        reader.readInt()    // 添加的方块数
        reader.readInt()    // 移除的方块数
        val importedFrom = reader.readString().ifEmpty { null }

        var loop = false
        var maxLoopCount = 0
        var loopStartTick = 0
        if (version >= 4) {
            loop = reader.readByte() != 0
            maxLoopCount = reader.readUnsignedByte()
            loopStartTick = reader.readShort()
        }

        // 解析音符
        // 跳步编码，先 tick 跳步后层跳步
        val customDiff = NbsInstrument.VANILLA_COUNT - firstCustomInstrument
        val noteLayers = HashMap<Int, MutableMap<Int, NbsNote>>()
        var tick = -1
        while (true) {
            val jumpTicks = reader.readShort()
            if (jumpTicks == 0) break
            if (jumpTicks < 0) throw NbsFormatException("Negative tick jump at byte ${reader.position}")
            tick += jumpTicks
            var layer = -1
            while (true) {
                val jumpLayers = reader.readShort()
                if (jumpLayers == 0) break
                if (jumpLayers < 0) throw NbsFormatException("Negative layer jump at byte ${reader.position}")
                layer += jumpLayers

                var instrument = reader.readUnsignedByte()
                // 按头部声明的起始槽位，将自定义乐器统一平移到现行槽位 16 起
                if (instrument >= firstCustomInstrument) {
                    instrument += customDiff
                }
                val key = reader.readUnsignedByte().coerceIn(0, 87)

                var velocity = 100
                var panning = 100
                var pitchCents = 0
                if (version >= 4) {
                    velocity = reader.readUnsignedByte()
                    // NBS 格式中 0 为右声道，统一换算为 0 为左
                    panning = 200 - reader.readUnsignedByte()
                    pitchCents = reader.readShort()
                }

                noteLayers.getOrPut(layer) { HashMap() }[tick] =
                    NbsNote(instrument, key, velocity, panning.coerceIn(0, 200), pitchCents)
            }
        }

        // 有效曲长：头部长度字段被忽略，以最后一个音符的 tick 推导（enda + 1）
        val length = tick + 1

        // 层 footer：对声明的每一层都有一条记录
        val layerMeta = HashMap<Int, Pair<String, Pair<Int, Int>>>() // index -> (name, volume, panning)
        for (i in 0 until layerCount) {
            val name = reader.readString()
            if (version >= 4) reader.readByte() // 层锁定
            val volume = reader.readUnsignedByte().coerceIn(0, 100)
            // NBS 格式中 0 为右声道，统一换算为 0 为左；v2 之前无层声像
            val panning = if (version >= 2) (200 - reader.readUnsignedByte()).coerceIn(0, 200) else 100
            layerMeta[i] = name to (volume to panning)
        }

        val customInstruments = ArrayList<NbsCustomInstrument>()
        val customCount = reader.readUnsignedByte()
        for (index in 0 until customCount) {
            val name = reader.readString()
            val file = reader.readString()
            val key = reader.readUnsignedByte()
            val pressKey = reader.readUnsignedByte()
            customInstruments.add(NbsCustomInstrument(index, name, file, key, pressKey))
        }

        val layers = noteLayers.mapNotNull { (index, notes) ->
            val meta = layerMeta[index]
            NbsLayer(
                index = index,
                name = meta?.first ?: "",
                volume = meta?.second?.first ?: 100,
                panning = meta?.second?.second ?: 100,
                notes = notes
            )
        }.associateBy { it.index }

        return NbsSong(
            version = version,
            lengthTicks = length,
            layerCount = layerCount,
            title = title,
            author = author,
            originalAuthor = originalAuthor,
            description = description,
            importedFrom = importedFrom,
            tempo = tempo,
            loop = loop,
            maxLoopCount = maxLoopCount,
            loopStartTick = loopStartTick,
            layers = layers,
            customInstruments = customInstruments
        )
    }

    /** 小端序字节读取器，越界即抛 [NbsFormatException] */
    private class Reader(private val data: ByteArray) {
        var position = 0
            private set

        private fun remaining(): Int = data.size - position

        private fun take(count: Int): Int {
            if (remaining() < count) {
                throw NbsFormatException("NBS file truncated at byte $position")
            }
            val start = position
            position += count
            return start
        }

        fun readByte(): Int = data[take(1)].toInt()

        fun readUnsignedByte(): Int = readByte() and 0xFF

        fun readShort(): Int {
            val start = take(2)
            return ((data[start].toInt() and 0xFF) or ((data[start + 1].toInt() and 0xFF) shl 8))
                .toShort().toInt()
        }

        fun readInt(): Int {
            val start = take(4)
            return (data[start].toInt() and 0xFF) or
                ((data[start + 1].toInt() and 0xFF) shl 8) or
                ((data[start + 2].toInt() and 0xFF) shl 16) or
                ((data[start + 3].toInt() and 0xFF) shl 24)
        }

        fun readString(): String {
            val length = readInt()
            if (length < 0 || remaining() < length) {
                throw NbsFormatException("NBS file truncated at byte $position (string length $length)")
            }
            val start = take(length)
            // ISO-8859-1：字节值直接映射到同码点字符，等价于逐字节 Latin-1 解码
            val chars = CharArray(length)
            for (i in 0 until length) {
                chars[i] = Char(data[start + i].toInt() and 0xFF)
            }
            return chars.concatToString().replace('\r', ' ')
        }
    }
}
