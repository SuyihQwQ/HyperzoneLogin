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

package icu.h2l.login.safe.config

import icu.h2l.api.config.HZLConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SafeConfigMappingTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `HZLConfig maps ip-limit keys and reads edited values`() {
        SafeConfigLoader.load(tempDir)
        val file = tempDir.resolve("safe.toml")

        val access = object : HZLConfig<SafeConfig>(tempDir, "safe.toml", { SafeConfig() }) {}
        access.reload()

        assertNotNull(access.get("config.safe.ip-limit.enable"), "ip-limit.enable must be mapped")
        assertNotNull(access.get("config.safe.ip-limit.max"), "ip-limit.max must be mapped")
        assertEquals(true, access.get("config.safe.ip-limit.enable"))
        assertEquals(3, access.get("config.safe.ip-limit.max"))

        Files.writeString(
            file,
            Files.readString(file)
                .replace("enable = true", "enable = false")
                .replace("max = 3", "max = 7"),
        )
        access.reload()
        assertEquals(false, access.get("config.safe.ip-limit.enable"))
        assertEquals(7, access.get("config.safe.ip-limit.max"))
    }
}
