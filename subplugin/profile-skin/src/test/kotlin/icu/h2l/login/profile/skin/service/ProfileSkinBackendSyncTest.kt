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

package icu.h2l.login.profile.skin.service

import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.util.GameProfile
import icu.h2l.api.player.HyperZonePlayer
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.Optional
import java.util.UUID

class ProfileSkinBackendSyncTest {
    @Test
    fun `send encodes textures and targets current server connection`() {
        val profile = GameProfile(
            UUID.fromString("11111111-2222-3333-4444-555555555555"),
            "Steve",
            listOf(GameProfile.Property("textures", "texture-value", "signature")),
        )
        val connection = mockk<ServerConnection>(relaxed = true)
        val proxyPlayer = mockk<Player>(relaxed = true)
        every { proxyPlayer.currentServer } returns Optional.of(connection)
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.getProxyPlayerOrNull() } returns proxyPlayer

        val channelSlot = slot<com.velocitypowered.api.proxy.messages.ChannelIdentifier>()
        val payloadSlot = slot<ByteArray>()
        every { connection.sendPluginMessage(capture(channelSlot), capture(payloadSlot)) } returns true

        assertTrue(ProfileSkinBackendSync.send(hyperPlayer, profile))
        assertEquals("hzl:backend-skin", channelSlot.captured.id)

        DataInputStream(ByteArrayInputStream(payloadSlot.captured)).use { input ->
            assertEquals(1, input.readUnsignedByte())
            assertEquals("11111111-2222-3333-4444-555555555555", input.readUTF())
            assertEquals("Steve", input.readUTF())
            assertEquals("texture-value", input.readUTF())
            assertEquals("signature", input.readUTF())
        }
    }
}
