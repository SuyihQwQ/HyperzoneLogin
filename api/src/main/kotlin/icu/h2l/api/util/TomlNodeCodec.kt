/*
 * This file is part of HyperZoneLogin, licensed under the GNU Affero General Public License v3.0 or later.
 *
 * Copyright (C) ksqeib (庆灵) <ksqeib@qq.com>
 * Copyright (C) contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 */

package icu.h2l.api.util

import org.spongepowered.configurate.CommentedConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.ConfigurationOptions
import org.tomlj.MutableTomlTable
import org.tomlj.Toml
import org.tomlj.TomlArray
import org.tomlj.TomlBindOptions
import org.tomlj.TomlComment
import org.tomlj.TomlParseResult
import org.tomlj.TomlTable
import org.tomlj.TomlWriteOptions
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime

/**
 * Configurate [CommentedConfigurationNode] 与 TOML 文档之间的转换器。
 *
 * - 读取：使用 Apache-2.0 的 `tomlj` 解析 TOML，并把节点注释（`# ...`）一并还原到
 *   Configurate 节点，供注释翻译与 `HZLConfig` 使用；
 * - 写入：将 Configurate 节点（含注释）转换为 `tomlj` 的可变表，再序列化为带注释、
 *   带表分区的 TOML 文本。
 *
 * 这样配置文件统一为 TOML，同时保留现有的 `@ConfigSerializable` / `@Comment` /
 * `HZLConfig` 体系，避免重写各模块的配置模型。
 */
internal object TomlNodeCodec {
    /**
     * 读取 TOML 文件为 Configurate 节点。
     *
     * @throws IllegalArgumentException 当 TOML 存在语法/语义错误时抛出，错误信息包含文件与具体位置
     */
    fun read(path: Path, options: ConfigurationOptions): CommentedConfigurationNode {
        val result = Toml.parse(path)
        if (result.hasErrors()) {
            val details = result.errors().joinToString("; ") { it.toString() }
            throw IllegalArgumentException("TOML 解析失败 (${path.fileName}): $details")
        }
        val root = CommentedConfigurationNode.root(options)
        populateNode(root, result)
        return root
    }

    /**
     * 将 Configurate 节点写入 TOML 文件。
     *
     * @param header 文件头注释行（不含 `#` 前缀）；空行会写成空行
     */
    fun write(path: Path, node: CommentedConfigurationNode, header: List<String> = emptyList()) {
        val result: TomlParseResult = Toml.parse("")
        writeTable(result, node, emptyList())

        val body = Toml.toToml(result, TomlBindOptions.defaults(), TomlWriteOptions.defaults()).trimEnd()
        val headerText = header.joinToString("\n") { line ->
            if (line.isBlank()) "" else "# $line"
        }.trimEnd()

        val content = buildString {
            if (headerText.isNotEmpty()) {
                append(headerText)
                append("\n\n")
            }
            if (body.isNotEmpty()) {
                append(body)
                append("\n")
            }
        }
        path.parent?.let { Files.createDirectories(it) }
        Files.writeString(path, content)
    }

    private fun populateNode(node: CommentedConfigurationNode, table: TomlTable) {
        // 使用 entrySet 而非 get(key)，避免带点号的引号键（如 config-comments 的平铺键）被误解析为路径。
        table.entrySet().forEach { entry ->
            val key = entry.key
            val child = node.node(key)
            val value = entry.value
            when (value) {
                is TomlTable -> {
                    if (value.keySet().isEmpty()) {
                        // 空表也要保留为真实 map 节点，避免往返读写后丢失 `[misc]` 这类空表。
                        child.set(emptyMap<String, Any>())
                    } else {
                        populateNode(child, value)
                    }
                }

                is TomlArray -> {
                    child.set(toKotlinList(value))
                }

                else -> {
                    child.set(toKotlinValue(value))
                }
            }
            table.comment(listOf(key), TomlComment.Placement.ABOVE)?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                child.comment(it)
            }
        }
    }

    private fun toKotlinList(array: TomlArray): List<Any?> {
        val list = ArrayList<Any?>(array.size())
        for (index in 0 until array.size()) {
            list.add(toKotlinValue(array.get(index)))
        }
        return list
    }

    private fun toKotlinValue(value: Any?): Any? {
        return when (value) {
            is TomlTable -> LinkedHashMap<String, Any?>().apply {
                value.entrySet().forEach { entry -> put(entry.key, toKotlinValue(entry.value)) }
            }

            is TomlArray -> toKotlinList(value)
            is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else value
            is OffsetDateTime, is LocalDateTime, is LocalDate, is LocalTime -> value.toString()
            else -> value
        }
    }

    private fun writeTable(target: MutableTomlTable, node: ConfigurationNode, path: List<String>) {
        val children = node.childrenMap().entries.toList()

        // TOML 要求根级/表内普通键值先于子表；按节点顺序输出标量与数组。
        children.filter { !it.value.isMap }.forEach { (key, child) ->
            val childPath = path + key.toString()
            val value = toTomlValue(child) ?: return@forEach
            target.set(childPath, value)
            applyComment(target, childPath, child)
        }

        // 子表：先创建空表以支持表头注释，再递归写入内容。
        children.filter { it.value.isMap }.forEach { (key, child) ->
            val childPath = path + key.toString()
            target.set(childPath, LinkedHashMap<String, Any?>())
            applyComment(target, childPath, child)
            writeTable(target, child, childPath)
        }
    }

    private fun applyComment(target: MutableTomlTable, path: List<String>, node: ConfigurationNode) {
        val lines = commentLines(node) ?: return
        target.setCommentAbove(path, lines)
    }

    private fun commentLines(node: ConfigurationNode): List<String>? {
        val raw = (node as? CommentedConfigurationNode)?.comment()?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val lines = raw.lineSequence()
            .map { line -> line.trim().removePrefix("#").trimStart() }
            .filter { it.isNotEmpty() }
            .toList()
        return lines.ifEmpty { null }
    }

    private fun toTomlValue(node: ConfigurationNode): Any? {
        if (node.isList) {
            return node.childrenList().map { child -> toTomlValue(child) }
        }
        if (node.isMap) {
            return LinkedHashMap<String, Any?>().apply {
                node.childrenMap().forEach { (key, child) -> put(key.toString(), toTomlValue(child)) }
            }
        }
        val raw = node.raw() ?: return null
        return when (raw) {
            is Boolean, is String, is Long, is Int, is Short, is Byte -> raw
            is Float -> raw.toDouble()
            is Double -> raw
            is Number -> raw.toLong()
            is Enum<*> -> raw.name
            is OffsetDateTime, is LocalDateTime, is LocalDate, is LocalTime -> raw.toString()
            else -> raw.toString()
        }
    }
}
