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
import icu.h2l.api.log.warn
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.player.PlayerGameModeTracker
import icu.h2l.login.profile.skin.config.ProfileSkinConfig
import icu.h2l.login.profile.skin.config.ProfileSkinDebug

/**
 * 皮肤晚到时的在线刷新广播。
 *
 * Floodgate/Bedrock 皮肤在 Java 登录完成之后才上传；若玩家已经进入游戏区，
 * 仅更新代理玩家档案不足以让其他 Java 客户端看到新皮肤，因此这里向可见玩家
 * 发送带最新 `textures` 的玩家列表更新包（1.19.3+ 用 `UpsertPlayerInfoPacket`，
 * 1.8–1.19.2 用 `LegacyPlayerListItemPacket`）。
 *
 * 广播范围由 [ProfileSkinConfig.broadcastScope] 控制：
 * - `same-server`（默认）：只发给与目标玩家当前同一后端的在线玩家，避免按后端隔离 Tab 的服务器
 *   出现“基岩版玩家跨后端显示”；
 * - `all`：发给全部在线玩家（适合全局 Tab 的服务器）。
 *
 * 通过构造参数 [packetSender] 注入发送实现，便于单元测试验证包内容与目标玩家。
 */
class ProfileSkinUpdateBroadcaster(
    private val proxy: ProxyServer,
    private val playerAccessor: HyperZonePlayerAccessor,
    private val config: ProfileSkinConfig = ProfileSkinConfig(),
    private val packetSender: (Player, Any) -> Unit = { player, packet -> sendPacketToPlayer(player, packet) },
) {
    /**
     * 以 [hyperZonePlayer] 当前可应用档案（含 runtime cache / 合并后的 textures）刷新所有在线玩家。
     *
     * @return 是否已将最新 textures 写入代理玩家档案（玩家在线且纹理可用）；调用方据此决定是否
     * 继续重试晚到广播（例如玩家仍在 CONFIGURATION 阶段，尚无 currentServer）。
     */
    fun broadcastSkinUpdate(hyperZonePlayer: HyperZonePlayer): Boolean {
        val profile = runCatching { hyperZonePlayer.getApplyGameProfile() }.getOrNull() ?: return false
        if (profile.properties.none { it.name.equals("textures", ignoreCase = true) }) {
            return false
        }
        val proxyPlayer = hyperZonePlayer.getProxyPlayerOrNull() ?: return false
        if (!proxyPlayer.isActive) {
            return false
        }
        val scopeAll = config.broadcastScope.trim().equals("all", ignoreCase = true)
        val targetServerName = serverNameOf(proxyPlayer)
        if (!scopeAll && targetServerName == null) {
            // 目标玩家尚未连上目标后端：仍先写入代理档案属性（放行流程可继续），但不向其他后端广播；
            // ProfileSkinService 会保留 pending 并在进入游戏区/重试时再按同后端范围发送。
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] skin update deferred: target=${hyperZonePlayer.logLabel} has no current server yet (scope=same-server)"
            }
        }

        // 同步代理玩家档案属性，保证后续再次 apply / 转发时保留该纹理。
        runCatching {
            proxyPlayer.setGameProfileProperties(profile.properties)
        }.onFailure { throwable ->
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] update proxy player properties failed: player=${hyperZonePlayer.logLabel}, reason=${throwable.message}"
            }
        }
        // 同时通知当前后端的 hzl-backend-companion（若安装），刷新后端侧 PlayerProfile 的 textures。
        ProfileSkinBackendSync.send(hyperZonePlayer, profile)

        val gameMode = PlayerGameModeTracker.gameModeFor(profile.id) ?: 0
        val recipients = runCatching { proxy.allPlayers.toList() }.getOrDefault(emptyList())
        ProfileSkinDebug.log {
            "[ProfileSkinFlow] broadcast skin update: player=${hyperZonePlayer.logLabel}, uuid=${profile.id}, online=${recipients.size}, gameMode=$gameMode, scope=${if (scopeAll) "all" else "same-server"}, server=$targetServerName"
        }
        recipients.forEach { recipient ->
            // 只向已 attach 且已连接目标服（PLAY 阶段）的玩家发送玩家列表更新，避免向等待区/配置阶段写 PLAY 包。
            val attached = runCatching {
                playerAccessor.getByPlayerOrNull(recipient)?.hasAttachedUser() == true
            }.getOrDefault(false)
            if (!attached || !recipient.currentServer.isPresent) {
                return@forEach
            }
            if (!scopeAll && (targetServerName == null || serverNameOf(recipient) != targetServerName)) {
                return@forEach
            }
            val packets = buildPackets(recipient.protocolVersion, profile, gameMode)
            if (packets.isEmpty()) {
                return@forEach
            }
            runCatching {
                packets.forEach { packet -> packetSender(recipient, packet) }
            }.onFailure { throwable ->
                warn {
                    "[ProfileSkinFlow] skin update broadcast failed: target=${hyperZonePlayer.logLabel}, recipient=${recipient.username}, reason=${throwable.message}"
                }
            }
        }
        return true
    }

    /** 本次皮肤更新的玩家列表包是否已经可以投递（same-server 模式下目标必须已连上后端）。 */
    fun isDeliveryComplete(hyperZonePlayer: HyperZonePlayer): Boolean {
        val proxyPlayer = hyperZonePlayer.getProxyPlayerOrNull() ?: return false
        if (!proxyPlayer.isActive) return false
        if (config.broadcastScope.trim().equals("all", ignoreCase = true)) return true
        return serverNameOf(proxyPlayer) != null
    }

    private fun serverNameOf(player: Player): String? = runCatching {
        player.currentServer.map { it.serverInfo.name }.orElse(null)
    }.getOrNull()

    internal fun buildPackets(protocolVersion: ProtocolVersion, profile: GameProfile, gameMode: Int = 0): List<Any> {
        return when {
            protocolVersion.noLessThan(ProtocolVersion.MINECRAFT_1_19_3) ->
                listOf(ProfileSkinPlayerInfoPackets.modernUpsert(profile, gameMode))

            protocolVersion.noLessThan(ProtocolVersion.MINECRAFT_1_8) ->
                listOf(ProfileSkinPlayerInfoPackets.legacyAdd(profile, gameMode))

            else -> emptyList()
        }
    }

    private companion object {
        fun sendPacketToPlayer(player: Player, packet: Any) {
            val connection = runCatching { player.minecraftConnection() }.getOrNull() ?: return
            if (!player.isActive || connection.mcIsClosed()) {
                return
            }
            connection.mcEventLoop().execute {
                runCatching {
                    if (!player.isActive || connection.mcIsClosed()) {
                        return@execute
                    }
                    connection.mcWrite(packet)
                }.onFailure { throwable ->
                    ProfileSkinDebug.log {
                        "[ProfileSkinFlow] skin update packet write failed: recipient=${player.username}, reason=${throwable.message}"
                    }
                }
            }
        }
    }
}
