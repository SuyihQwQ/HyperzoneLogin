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

package icu.h2l.api.player

import com.velocitypowered.api.proxy.Player
import io.netty.channel.Channel
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 记录代理从后端观察到的玩家游戏模式（生存/创造/冒险/旁观）。
 *
 * 背景：Velocity 的 `UpsertPlayerInfoPacket` / `LegacyPlayerListItemPacket` 的
 * `ADD_PLAYER` 动作会携带 gameMode 字段（默认 0=生存）。皮肤 self replay / 晚到广播
 * 如果直接用默认 0 构造玩家列表更新包，会把客户端玩家列表中的旁观模式覆盖成生存，
 * 导致客户端旁观模式无法穿墙（Velocity 已知问题）。
 *
 * 核心通过客户端出站包观察后端下发的 `JoinGamePacket`、`RespawnPacket`、
 * `UpsertPlayerInfoPacket`（含 `ADD_PLAYER`/`UPDATE_GAME_MODE`）并记录到本对象；
 * 皮肤模块在构造玩家列表更新包时读取真实游戏模式。
 */
object PlayerGameModeTracker {
    private val byUuid = ConcurrentHashMap<UUID, Int>()
    private val byChannel = ConcurrentHashMap<Channel, Int>()

    fun record(uuid: UUID, gameMode: Int) {
        byUuid[uuid] = normalize(gameMode)
    }

    fun record(channel: Channel, gameMode: Int) {
        byChannel[channel] = normalize(gameMode)
    }

    fun gameModeFor(uuid: UUID): Int? = byUuid[uuid]

    fun gameModeFor(channel: Channel): Int? = byChannel[channel]

    fun gameModeFor(player: Player): Int? {
        byUuid[player.uniqueId]?.let { return it }
        return runCatching { byChannel[player.getChannel()] }.getOrNull()
    }

    fun clear(channel: Channel, uuid: UUID? = null) {
        byChannel.remove(channel)
        uuid?.let { byUuid.remove(it) }
    }

    fun clearUuid(uuid: UUID) {
        byUuid.remove(uuid)
    }

    fun clearAll() {
        byUuid.clear()
        byChannel.clear()
    }

    private fun normalize(gameMode: Int): Int = gameMode and 0x7
}
