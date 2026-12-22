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

import com.velocitypowered.proxy.protocol.packet.JoinGamePacket
import com.velocitypowered.proxy.protocol.packet.RespawnPacket
import com.velocitypowered.proxy.protocol.packet.UpsertPlayerInfoPacket
import icu.h2l.api.player.PlayerGameModeTracker
import io.netty.channel.embedded.EmbeddedChannel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.EnumSet
import java.util.UUID

class ClientGameModeTrackerHandlerTest {
    @AfterEach
    fun tearDown() {
        PlayerGameModeTracker.clearAll()
    }

    @Test
    fun `tracks self game mode from join game and respawn packets`() {
        val channel = EmbeddedChannel()
        channel.pipeline().addLast(ClientGameModeTrackerHandler(channel))

        channel.writeOutbound(JoinGamePacket().apply { gamemode = 3 })
        assertEquals(3, PlayerGameModeTracker.gameModeFor(channel))

        channel.writeOutbound(RespawnPacket().apply { gamemode = 1 })
        assertEquals(1, PlayerGameModeTracker.gameModeFor(channel))

        channel.finishAndReleaseAll()
    }

    @Test
    fun `tracks player info game mode updates by uuid`() {
        val channel = EmbeddedChannel()
        channel.pipeline().addLast(ClientGameModeTrackerHandler(channel))
        val targetUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")

        val addEntry = UpsertPlayerInfoPacket.Entry(targetUuid).apply { gameMode = 3 }
        channel.writeOutbound(
            UpsertPlayerInfoPacket(
                EnumSet.of(UpsertPlayerInfoPacket.Action.ADD_PLAYER),
                listOf(addEntry),
            )
        )
        assertEquals(3, PlayerGameModeTracker.gameModeFor(targetUuid))

        val updateEntry = UpsertPlayerInfoPacket.Entry(targetUuid).apply { gameMode = 0 }
        channel.writeOutbound(
            UpsertPlayerInfoPacket(
                EnumSet.of(UpsertPlayerInfoPacket.Action.UPDATE_GAME_MODE),
                listOf(updateEntry),
            )
        )
        assertEquals(0, PlayerGameModeTracker.gameModeFor(targetUuid))

        channel.finishAndReleaseAll()
    }

    @Test
    fun `ignores player info packets without game mode actions`() {
        val channel = EmbeddedChannel()
        channel.pipeline().addLast(ClientGameModeTrackerHandler(channel))
        val targetUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")

        val entry = UpsertPlayerInfoPacket.Entry(targetUuid).apply { gameMode = 3 }
        channel.writeOutbound(
            UpsertPlayerInfoPacket(
                EnumSet.of(UpsertPlayerInfoPacket.Action.UPDATE_LATENCY),
                listOf(entry),
            )
        )
        assertEquals(null, PlayerGameModeTracker.gameModeFor(targetUuid))

        channel.finishAndReleaseAll()
    }
}
