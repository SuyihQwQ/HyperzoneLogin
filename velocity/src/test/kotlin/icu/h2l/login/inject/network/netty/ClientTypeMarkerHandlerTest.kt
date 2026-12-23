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

package icu.h2l.login.inject.network.netty

import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import io.mockk.mockk
import io.mockk.verify
import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

class ClientTypeMarkerHandlerTest {
    @Test
    fun `netease marker updates login method and passes packet through`() {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        val channel = EmbeddedChannel(ClientTypeMarkerHandler { player })
        val packet = markerPacket("hzl:client-type", "netease")

        channel.writeInbound(packet)

        verify(exactly = 1) {
            player.updateLoginMethod(
                HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_NETEASE)
            )
        }
        assertSame(packet, channel.readInbound<PluginMessagePacket>())
        channel.finishAndReleaseAll()
    }

    @Test
    fun `international marker updates login method`() {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        val channel = EmbeddedChannel(ClientTypeMarkerHandler { player })
        val packet = markerPacket("hzl:client-type", "international")

        channel.writeInbound(packet)

        verify(exactly = 1) {
            player.updateLoginMethod(
                HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL)
            )
        }
        assertSame(packet, channel.readInbound<PluginMessagePacket>())
        channel.finishAndReleaseAll()
    }

    @Test
    fun `backend route payload updates Velocity backend attempts`() {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        val channel = EmbeddedChannel(ClientTypeMarkerHandler { player })
        val packet = markerPacket("hzl:backend-route", "lobby\nsurvival\nlobby")

        channel.writeInbound(packet)

        verify(exactly = 1) { player.updateBackendAttempts(listOf("lobby", "survival")) }
        assertSame(packet, channel.readInbound<PluginMessagePacket>())
        channel.finishAndReleaseAll()
    }

    @Test
    fun `unrelated plugin channel or unknown payload is ignored`() {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        val channel = EmbeddedChannel(ClientTypeMarkerHandler { player })
        val otherChannel = markerPacket("brand", "netease")
        val unknownPayload = markerPacket("hzl:client-type", "something-else")

        channel.writeInbound(otherChannel)
        channel.writeInbound(unknownPayload)

        verify(exactly = 0) { player.updateLoginMethod(any()) }
        assertSame(otherChannel, channel.readInbound<PluginMessagePacket>())
        assertSame(unknownPayload, channel.readInbound<PluginMessagePacket>())
        assertNull(channel.readInbound<PluginMessagePacket>())
        channel.finishAndReleaseAll()
    }

    private fun markerPacket(channelName: String, payload: String): PluginMessagePacket {
        return PluginMessagePacket(
            channelName,
            Unpooled.copiedBuffer(payload, StandardCharsets.UTF_8),
        )
    }
}
