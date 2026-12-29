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

import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier
import com.velocitypowered.api.util.GameProfile
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.profile.skin.config.ProfileSkinDebug
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * 向玩家当前后端发送晚到皮肤更新，供 hzl-backend-companion（Paper 插件）刷新后端侧 PlayerProfile。
 *
 * legacy / bungeeguard 的转发属性只在握手阶段发送一次；晚到皮肤通过此频道单独同步。
 */
internal object ProfileSkinBackendSync {
    const val CHANNEL_ID = "hzl:backend-skin"
    private val CHANNEL = MinecraftChannelIdentifier.from(CHANNEL_ID)

    fun send(hyperZonePlayer: HyperZonePlayer, profile: GameProfile): Boolean {
        val proxyPlayer = hyperZonePlayer.getProxyPlayerOrNull() ?: return false
        val serverConnection = proxyPlayer.currentServer.orElse(null) ?: return false
        val textures = profile.properties.firstOrNull { it.name.equals("textures", ignoreCase = true) } ?: return false
        val payload = ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeByte(1)
                out.writeUTF(profile.id.toString())
                out.writeUTF(profile.name)
                out.writeUTF(textures.value)
                out.writeUTF(textures.signature.orEmpty())
            }
            bytes.toByteArray()
        }
        return runCatching {
            serverConnection.sendPluginMessage(CHANNEL, payload)
        }.onFailure { throwable ->
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] backend skin sync failed: player=${hyperZonePlayer.logLabel}, reason=${throwable.message}"
            }
        }.getOrDefault(false)
    }
}
