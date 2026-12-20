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

package icu.h2l.login.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class StartConfigLoaderTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `creates start toml with bilingual comments and defaults`() {
        val config = StartConfigLoader.load(tempDir)

        assertEquals("zh_cn", config.language)
        assertFalse(config.ready)
        val file = tempDir.resolve("start.toml")
        assertTrue(Files.exists(file))
        val content = Files.readString(file, StandardCharsets.UTF_8)
        assertTrue(content.contains("# HyperZoneLogin — 启动前置配置 / Startup Pre-configuration"), content)
        assertTrue(content.contains("# 配置注释语言：zh_cn（简体中文）/ en_us（English）"), content)
        assertTrue(content.contains("# 就绪标志：完成配置后改为 true，插件才会正常启动"), content)
        assertTrue(content.contains("language = \"zh_cn\""), content)
        assertTrue(content.contains("ready = false"), content)
    }

    @Test
    fun `reads existing start toml values`() {
        Files.writeString(
            tempDir.resolve("start.toml"),
            "language = \"en_us\"\nready = true\n",
            StandardCharsets.UTF_8,
        )

        val config = StartConfigLoader.load(tempDir)

        assertEquals("en_us", config.language)
        assertTrue(config.ready)
    }

    @Test
    fun `migrates legacy start conf and keeps values`() {
        Files.writeString(
            tempDir.resolve("start.conf"),
            "language = \"en_us\"\nready = true\n",
            StandardCharsets.UTF_8,
        )

        val config = StartConfigLoader.load(tempDir)

        assertEquals("en_us", config.language)
        assertTrue(config.ready)
        assertTrue(Files.exists(tempDir.resolve("start.toml")))
        assertTrue(Files.exists(tempDir.resolve("start.conf.bak")))
        assertFalse(Files.exists(tempDir.resolve("start.conf")))
        val content = Files.readString(tempDir.resolve("start.toml"), StandardCharsets.UTF_8)
        assertTrue(content.contains("# HyperZoneLogin — 启动前置配置 / Startup Pre-configuration"), content)
        assertTrue(content.contains("language = \"en_us\""), content)
        assertTrue(content.contains("ready = true"), content)
    }
}
