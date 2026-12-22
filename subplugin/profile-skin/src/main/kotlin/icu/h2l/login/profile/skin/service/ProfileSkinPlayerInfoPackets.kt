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

import com.velocitypowered.api.util.GameProfile
import com.velocitypowered.proxy.protocol.packet.LegacyPlayerListItemPacket
import com.velocitypowered.proxy.protocol.packet.UpsertPlayerInfoPacket
import java.util.EnumSet

/**
 * 构造携带完整 profile 属性（含 textures）的玩家列表更新包。
 *
 * 供 self skin replay（本人 tab 回放）与皮肤晚到后的全体玩家刷新共用。
 */
internal object ProfileSkinPlayerInfoPackets {
    fun modernUpsert(profile: GameProfile, gameMode: Int = 0): UpsertPlayerInfoPacket {
        val entry = UpsertPlayerInfoPacket.Entry(profile.id)
        entry.profile = profile
        entry.latency = 0
        entry.gameMode = gameMode
        entry.isListed = true
        return UpsertPlayerInfoPacket(
            EnumSet.of(
                UpsertPlayerInfoPacket.Action.ADD_PLAYER,
                UpsertPlayerInfoPacket.Action.UPDATE_LATENCY,
                UpsertPlayerInfoPacket.Action.UPDATE_LISTED,
            ),
            listOf(entry),
        )
    }

    fun legacyAdd(profile: GameProfile, gameMode: Int = 0): LegacyPlayerListItemPacket {
        val item = LegacyPlayerListItemPacket.Item(profile.id)
            .setName(profile.name)
            .setProperties(profile.properties)
            .setGameMode(gameMode)
            .setLatency(0)
        return LegacyPlayerListItemPacket(LegacyPlayerListItemPacket.ADD_PLAYER, listOf(item))
    }
}
