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
import icu.h2l.login.manager.HyperZonePlayerManager
import io.netty.channel.Channel
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise

/**
 * 客户端出站包观察器：跟踪后端下发给客户端的游戏模式。
 *
 * 皮肤 self replay / 晚到广播在构造 `UpsertPlayerInfoPacket`/`LegacyPlayerListItemPacket`
 * 时必须携带真实 gameMode；否则 `ADD_PLAYER` 的默认 0（生存）会覆盖客户端玩家列表中的
 * 旁观模式，导致旁观无法穿墙（Velocity 已知问题）。
 *
 * 观察来源：
 * - `JoinGamePacket` / `RespawnPacket`：当前玩家自身游戏模式；
 * - `UpsertPlayerInfoPacket`：后端广播的 `ADD_PLAYER` / `UPDATE_GAME_MODE` 条目（含其他玩家，
 *   也含 Paper 在 `/gamemode` 时向其他玩家广播的 `UPDATE_GAME_MODE`）。
 *
 * 本 handler 只观察并原样放行，不修改任何包。
 */
internal class ClientGameModeTrackerHandler(
    private val channel: Channel,
) : ChannelDuplexHandler() {
    override fun write(ctx: ChannelHandlerContext, msg: Any?, promise: ChannelPromise?) {
        runCatching { track(msg) }
        super.write(ctx, msg, promise)
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        PlayerGameModeTracker.clear(channel)
        super.channelInactive(ctx)
    }

    private fun track(msg: Any?) {
        when (msg) {
            is JoinGamePacket -> recordSelf(msg.gamemode)
            is RespawnPacket -> recordSelf(msg.gamemode)
            is UpsertPlayerInfoPacket -> {
                if (msg.containsAction(UpsertPlayerInfoPacket.Action.ADD_PLAYER) ||
                    msg.containsAction(UpsertPlayerInfoPacket.Action.UPDATE_GAME_MODE)
                ) {
                    msg.entries.forEach { entry ->
                        PlayerGameModeTracker.record(entry.profileId, entry.gameMode)
                    }
                }
            }
        }
    }

    private fun recordSelf(rawGameMode: Int) {
        PlayerGameModeTracker.record(channel, rawGameMode)
        val hyperPlayer = HyperZonePlayerManager.getByChannelOrNull(channel) ?: return
        val selfUuid = hyperPlayer.activeInGameProfile?.uuid ?: hyperPlayer.loginSuccessIdentity.uuid
        PlayerGameModeTracker.record(selfUuid, rawGameMode)
    }
}
