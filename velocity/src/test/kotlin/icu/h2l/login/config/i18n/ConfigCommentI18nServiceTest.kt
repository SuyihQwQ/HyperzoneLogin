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

package icu.h2l.login.config.i18n

import net.kyori.adventure.text.logger.slf4j.ComponentLogger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class ConfigCommentI18nServiceTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `copies bundled toml config comments and translates keys`() {
        val service = ConfigCommentI18nService(tempDir, ComponentLogger.logger("ConfigCommentI18nServiceTest"), "zh_cn")

        assertTrue(Files.exists(tempDir.resolve("config-comments/zh_cn.toml")))
        assertTrue(Files.exists(tempDir.resolve("config-comments/en_us.toml")))
        assertTrue(service.translate("config.not-exists").isNullOrBlank())
        assertFalse(service.translate("config.core.database").isNullOrBlank())
        assertFalse(service.translate("config.vserver.outpre.struck-online-mode").isNullOrBlank())
    }

    @Test
    fun `migrates legacy config comment conf files`() {
        Files.createDirectories(tempDir.resolve("config-comments"))
        Files.writeString(
            tempDir.resolve("config-comments/zh_cn.conf"),
            "\"config.core.database\" = \"旧版数据库注释\"\n",
            StandardCharsets.UTF_8,
        )

        val service = ConfigCommentI18nService(tempDir, ComponentLogger.logger("ConfigCommentI18nServiceTest"), "zh_cn")

        assertTrue(Files.exists(tempDir.resolve("config-comments/zh_cn.toml")))
        assertTrue(Files.exists(tempDir.resolve("config-comments/zh_cn.conf.bak")))
        assertEquals("旧版数据库注释", service.translate("config.core.database"))
    }
}
