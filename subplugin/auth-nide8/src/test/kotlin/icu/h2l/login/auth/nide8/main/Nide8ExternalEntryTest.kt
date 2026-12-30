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

package icu.h2l.login.auth.nide8.main

import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.message.HyperZoneMessageService
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.login.auth.online.api.YggdrasilExternalEntryRegistry
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Nide8ExternalEntryTest {
    @TempDir
    lateinit var tempDir: Path

    @BeforeEach
    fun setUp() {
        YggdrasilExternalEntryRegistry.clear()
        HyperZoneMessageServiceProvider.bind(mockk<HyperZoneMessageService>(relaxed = true))
    }

    @AfterEach
    fun tearDown() {
        YggdrasilExternalEntryRegistry.clear()
    }

    @Test
    fun `register exposes nide8 as external yggdrasil entry with nide8 metadata`() {
        val entryDir = tempDir.resolve("auth-nide8")
        Files.createDirectories(entryDir)
        Files.writeString(
            entryDir.resolve("nide8.toml"),
            """
            id = "nide8"
            name = "MC统一通行证"

            [nide8]
            server-id = "0123456789abcdef0123456789abcdef"
            pass-nide8-uuid-to-profile-resolve = true
            timeout = 10000
            """.trimIndent() + "\n",
        )
        val proxy = mockk<ProxyServer>(relaxed = true)
        val api = mockk<HyperZoneApi>(relaxed = true)
        every { api.dataDirectory } returns tempDir
        every { api.proxy } returns proxy

        Nide8SubModule().register(api)

        val external = YggdrasilExternalEntryRegistry.find("nide8")
        assertNotNull(external)
        external!!
        assertEquals("nide8:nide8", external.channelId)
        assertEquals("nide8", external.profileChannel)
        assertEquals(HyperZoneLoginMethodKind.NIDE8, external.loginMethod?.kind)
        assertEquals(
            "https://auth.mc-user.com:233/0123456789abcdef0123456789abcdef/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}",
            external.config.yggdrasil.url,
        )
    }
}
