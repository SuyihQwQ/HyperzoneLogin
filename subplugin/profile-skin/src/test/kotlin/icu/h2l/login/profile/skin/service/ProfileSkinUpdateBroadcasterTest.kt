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

import com.velocitypowered.api.network.ProtocolVersion
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.util.GameProfile
import com.velocitypowered.proxy.protocol.packet.LegacyPlayerListItemPacket
import com.velocitypowered.proxy.protocol.packet.UpsertPlayerInfoPacket
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.player.PlayerGameModeTracker
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class ProfileSkinUpdateBroadcasterTest {
    private val texture = GameProfile.Property("textures", "texture-value", "texture-signature")
    private val profile = GameProfile(
        UUID.fromString("11111111-1111-1111-1111-111111111111"),
        "BedrockPlayer",
        listOf(texture),
    )

    @AfterEach
    fun tearDown() {
        PlayerGameModeTracker.clearAll()
    }

    @Test
    fun `buildPackets picks packet type by protocol version and keeps game mode`() {
        val broadcaster = ProfileSkinUpdateBroadcaster(
            mockk(relaxed = true),
            mockk<HyperZonePlayerAccessor>(relaxed = true),
        )

        val modern = broadcaster.buildPackets(ProtocolVersion.MINECRAFT_1_21, profile, gameMode = 3)
        assertEquals(1, modern.size)
        val modernPacket = modern.single() as UpsertPlayerInfoPacket
        assertEquals(3, modernPacket.entries.single().gameMode)

        val legacy = broadcaster.buildPackets(ProtocolVersion.MINECRAFT_1_19_1, profile, gameMode = 3)
        assertEquals(1, legacy.size)
        val legacyPacket = legacy.single() as LegacyPlayerListItemPacket
        assertEquals(3, legacyPacket.items.single().gameMode)

        assertTrue(broadcaster.buildPackets(ProtocolVersion.MINECRAFT_1_7_6, profile).isEmpty())
    }

    @Test
    fun `broadcast updates proxy profile and sends packets to supported recipients`() {
        val proxy = mockk<ProxyServer>(relaxed = true)
        val targetProxy = mockk<Player>(relaxed = true)
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.getApplyGameProfile() } returns profile
        every { hyperPlayer.getProxyPlayerOrNull() } returns targetProxy
        every { hyperPlayer.logLabel } returns "BedrockPlayer"
        every { targetProxy.isActive } returns true

        val modern = recipient("JavaModern", ProtocolVersion.MINECRAFT_1_21, attached = true)
        val legacy = recipient("JavaLegacy", ProtocolVersion.MINECRAFT_1_19_1, attached = true)
        val unsupported = recipient("JavaOld", ProtocolVersion.MINECRAFT_1_7_6, attached = true)
        val waiting = recipient("Waiting", ProtocolVersion.MINECRAFT_1_21, attached = false)
        every { proxy.allPlayers } returns listOf(modern, legacy, unsupported, waiting)
        val accessor = mockk<HyperZonePlayerAccessor>(relaxed = true)
        every { accessor.getByPlayerOrNull(modern) } returns attachedHyperPlayer()
        every { accessor.getByPlayerOrNull(legacy) } returns attachedHyperPlayer()
        every { accessor.getByPlayerOrNull(unsupported) } returns attachedHyperPlayer()
        every { accessor.getByPlayerOrNull(waiting) } returns mockk<HyperZonePlayer>(relaxed = true).also {
            every { it.hasAttachedUser() } returns false
        }

        PlayerGameModeTracker.record(profile.id, 3)
        val sent = mutableListOf<Pair<Player, Any>>()
        val broadcaster = ProfileSkinUpdateBroadcaster(proxy, accessor) { player, packet -> sent += player to packet }

        assertTrue(broadcaster.broadcastSkinUpdate(hyperPlayer))

        verify(exactly = 1) { targetProxy.setGameProfileProperties(listOf(texture)) }
        assertEquals(listOf(modern, legacy), sent.map { it.first })
        val modernPacket = sent[0].second as UpsertPlayerInfoPacket
        assertEquals(profile, modernPacket.entries.single().profile)
        assertEquals(3, modernPacket.entries.single().gameMode)
        assertTrue(modernPacket.containsAction(UpsertPlayerInfoPacket.Action.ADD_PLAYER))
        val legacyPacket = sent[1].second as LegacyPlayerListItemPacket
        val legacyItem = legacyPacket.items.single()
        assertEquals(profile.name, legacyItem.name)
        assertEquals(listOf(texture), legacyItem.properties)
        assertEquals(3, legacyItem.gameMode)
    }

    @Test
    fun `broadcast is skipped when profile has no textures`() {
        val proxy = mockk<ProxyServer>(relaxed = true)
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.getApplyGameProfile() } returns GameProfile(profile.id, profile.name, emptyList())
        val sent = mutableListOf<Pair<Player, Any>>()
        val broadcaster = ProfileSkinUpdateBroadcaster(
            proxy,
            mockk<HyperZonePlayerAccessor>(relaxed = true),
        ) { player, packet -> sent += player to packet }

        assertFalse(broadcaster.broadcastSkinUpdate(hyperPlayer))

        assertTrue(sent.isEmpty())
    }

    @Test
    fun `broadcast returns false when target proxy is inactive`() {
        val proxy = mockk<ProxyServer>(relaxed = true)
        val targetProxy = mockk<Player>(relaxed = true)
        every { targetProxy.isActive } returns false
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.getApplyGameProfile() } returns profile
        every { hyperPlayer.getProxyPlayerOrNull() } returns targetProxy
        val sent = mutableListOf<Pair<Player, Any>>()
        val broadcaster = ProfileSkinUpdateBroadcaster(
            proxy,
            mockk<HyperZonePlayerAccessor>(relaxed = true),
        ) { player, packet -> sent += player to packet }

        assertFalse(broadcaster.broadcastSkinUpdate(hyperPlayer))
        assertTrue(sent.isEmpty())
    }

    private fun recipient(name: String, protocolVersion: ProtocolVersion, attached: Boolean): Player {
        val player = mockk<Player>(relaxed = true)
        every { player.username } returns name
        every { player.protocolVersion } returns protocolVersion
        every { player.currentServer } returns java.util.Optional.of(mockk(relaxed = true))
        return player
    }

    private fun attachedHyperPlayer(): HyperZonePlayer {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        every { player.hasAttachedUser() } returns true
        return player
    }
}
