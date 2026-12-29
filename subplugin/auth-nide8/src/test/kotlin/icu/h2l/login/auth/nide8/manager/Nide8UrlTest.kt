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

package icu.h2l.login.auth.nide8.manager

import icu.h2l.login.auth.nide8.config.buildNide8HasJoinedUrl

import icu.h2l.api.util.ConfigLoader
import icu.h2l.login.auth.nide8.config.EntryConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Nide8UrlTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `builds default nide8 hasJoined url from server id`() {
        assertEquals(
            "https://auth.mc-user.com:233/0123456789abcdef0123456789abcdef/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}",
            buildNide8HasJoinedUrl("0123456789abcdef0123456789abcdef", ""),
        )
    }

    @Test
    fun `generated nide8 entry config has server id but no url field`() {
        ConfigLoader.loadConfig<EntryConfig>(
            dataDirectory = tempDir,
            fileName = "nide8.toml",
            defaultProvider = { EntryConfig().apply { id = "nide8"; name = "MC统一通行证" } },
            forceSaveHook = { _, _ -> true },
        )

        val text = Files.readString(tempDir.resolve("nide8.toml"))
        assertTrue(text.contains("server-id"))
        assertTrue(text.contains("api-root"))
        assertFalse(text.contains("url ="))
    }

    @Test
    fun `applies api root override without duplicating slash`() {
        assertEquals(
            "https://auth.example.test/nide8/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}",
            buildNide8HasJoinedUrl("0123456789abcdef0123456789abcdef", "https://auth.example.test/nide8/"),
        )
    }
}
