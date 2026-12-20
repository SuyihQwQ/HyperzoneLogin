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

import icu.h2l.api.config.HZLConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Comment
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class TomlConfigMigrationTest {

    @ConfigSerializable
    data class TestConfig(
        @Comment("test.comment")
        val value: String = "default",
        @Comment("test.table")
        val table: TableConfig = TableConfig(),
        @Comment("test.misc")
        val misc: MiscConfig = MiscConfig(),
    ) {
        @ConfigSerializable
        class MiscConfig

        @ConfigSerializable
        data class TableConfig(
            @Comment("test.table.number")
            val number: Int = 1,
            @Comment("test.table.items")
            val items: List<String> = listOf("a", "b"),
        )
    }

    @TempDir
    lateinit var tempDir: Path

    @AfterEach
    fun tearDown() {
        ConfigCommentTranslatorProvider.clear()
    }

    @Test
    fun `migrates legacy conf to toml and keeps values`() {
        Files.writeString(
            tempDir.resolve("legacy.conf"),
            """
            # 旧版注释
            value = "legacy-value"
            table {
                number = 7
                items = ["x", "y"]
            }
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        val loaded = ConfigLoader.loadConfig<TestConfig>(
            dataDirectory = tempDir,
            fileName = "legacy.toml",
            defaultProvider = { TestConfig() },
        )

        assertEquals("legacy-value", loaded.value)
        assertEquals(7, loaded.table.number)
        assertEquals(listOf("x", "y"), loaded.table.items)

        val tomlFile = tempDir.resolve("legacy.toml")
        assertTrue(Files.exists(tomlFile), "迁移后应生成 legacy.toml")
        assertFalse(Files.exists(tempDir.resolve("legacy.conf")), "旧文件应被重命名")
        assertTrue(Files.exists(tempDir.resolve("legacy.conf.bak")), "旧文件应备份为 .conf.bak")

        val content = Files.readString(tomlFile, StandardCharsets.UTF_8)
        assertTrue(content.startsWith("# HyperZoneLogin 配置文件（TOML）"), "应写入 TOML 文件头: $content")
        assertTrue(content.contains("value = \"legacy-value\""), "应保留旧值: $content")
        assertTrue(content.contains("[table]"), "应生成 TOML 表: $content")
        assertTrue(content.contains("number = 7"), "应保留嵌套旧值: $content")
        assertTrue(content.contains("items = [\"x\", \"y\"]"), "应保留数组值: $content")
    }

    @Test
    fun `readNode migrates legacy conf without rewriting values`() {
        Files.writeString(tempDir.resolve("probe.conf"), "value = \"from-legacy\"\n", StandardCharsets.UTF_8)

        val node = ConfigLoader.readNode(tempDir.resolve("probe.toml"))

        assertEquals("from-legacy", node.node("value").string)
        assertTrue(Files.exists(tempDir.resolve("probe.toml")))
        assertTrue(Files.exists(tempDir.resolve("probe.conf.bak")))
    }

    @Test
    fun `writes translated comments and preserves them across set and regenerate`() {
        ConfigCommentTranslatorProvider.bind(object : ConfigCommentTranslator {
            // 与真实翻译器一致：未知键返回 null，避免对已翻译注释二次翻译。
            override fun translate(key: String): String? = if (key.startsWith("test.")) "注释:$key" else null
            override fun reload() = Unit
        })

        ConfigLoader.loadConfig<TestConfig>(
            dataDirectory = tempDir,
            fileName = "commented.toml",
            defaultProvider = { TestConfig() },
        )

        val file = tempDir.resolve("commented.toml")
        val initial = Files.readString(file, StandardCharsets.UTF_8)
        assertTrue(initial.contains("# 注释:test.comment"), "标量注释应被翻译: $initial")
        assertTrue(initial.contains("# 注释:test.table"), "表注释应被翻译: $initial")
        assertTrue(initial.contains("# 注释:test.table.number"), "嵌套标量注释应被翻译: $initial")
        assertTrue(initial.contains("[table]"), "应输出嵌套表: $initial")
        assertTrue(initial.contains("# 注释:test.misc"), "空表注释应被保留: $initial")
        assertTrue(initial.contains("[misc]"), "空表应被保留: $initial")

        val access = object : HZLConfig<TestConfig>(tempDir, "commented.toml", { TestConfig() }) {}
        access.reload()
        assertEquals("default", access.get("test.comment"))
        assertEquals(1, access.get("test.table.number"))

        access.set("test.comment", "changed")
        val afterSet = Files.readString(file, StandardCharsets.UTF_8)
        assertTrue(afterSet.contains("value = \"changed\""), "set 应写回新值: $afterSet")
        assertTrue(afterSet.contains("# 注释:test.comment"), "set 后应保留注释: $afterSet")
        assertEquals(1, Regex("HyperZoneLogin 配置文件").findAll(afterSet).count(), "set 不应重复追加文件头: $afterSet")

        // 手工制造一个多余键，再验证 regenerate 会删除它并保留旧值与注释。
        Files.writeString(file, afterSet + "\nextra-key = \"remove-me\"\n", StandardCharsets.UTF_8)
        access.regenerate()
        val afterRegenerate = Files.readString(file, StandardCharsets.UTF_8)
        assertTrue(afterRegenerate.contains("value = \"changed\""), "regenerate 应保留旧值: $afterRegenerate")
        assertTrue(afterRegenerate.contains("# 注释:test.comment"), "regenerate 应保留注释: $afterRegenerate")
        assertFalse(afterRegenerate.contains("extra-key"), "regenerate 应删除多余键: $afterRegenerate")
        assertEquals(1, Regex("HyperZoneLogin 配置文件").findAll(afterRegenerate).count(), "regenerate 不应重复追加文件头: $afterRegenerate")
        assertNotNull(access.get("test.table.items"))
    }
}
