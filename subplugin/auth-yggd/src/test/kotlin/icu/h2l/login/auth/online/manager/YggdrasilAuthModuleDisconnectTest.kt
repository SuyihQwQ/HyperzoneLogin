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

package icu.h2l.login.auth.online.manager

import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.online.db.EntryDatabaseHelper
import icu.h2l.login.auth.online.db.EntryTableManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.netty.channel.Channel
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test
import java.util.UUID

class YggdrasilAuthModuleDisconnectTest {
    @Test
    fun `startYggdrasilAuth does not throw when player already disconnected`() {
        val channel = mockk<Channel>(relaxed = true)
        val accessor = mockk<HyperZonePlayerAccessor>(relaxed = true)
        every { accessor.getByChannelOrNull(channel) } returns null
        val module = YggdrasilAuthModule(
            proxy = mockk<ProxyServer>(relaxed = true),
            entryConfigManager = mockk<EntryConfigManager>(relaxed = true),
            databaseManager = mockk<HyperZoneDatabaseManager>(relaxed = true),
            entryTableManager = mockk<EntryTableManager>(relaxed = true),
            entryDatabaseHelper = mockk<EntryDatabaseHelper>(relaxed = true),
            userService = mockk<HyperZoneUserService>(relaxed = true),
            playerAccessor = accessor,
        )

        assertDoesNotThrow {
            module.startYggdrasilAuth(
                channel = channel,
                username = "Player",
                uuid = UUID.randomUUID(),
                serverId = "server",
                playerIp = "127.0.0.1",
            )
        }
        verify(exactly = 0) { accessor.getByChannel(channel) }
    }
}
