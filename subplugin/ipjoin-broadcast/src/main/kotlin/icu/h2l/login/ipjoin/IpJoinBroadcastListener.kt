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

package icu.h2l.login.ipjoin

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.event.area.GameAreaEnterEvent
import icu.h2l.api.player.BackendAttemptListOverrideRegistry
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.ipjoin.config.IpJoinBroadcastConfig
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.logging.Logger

/**
 * 进服 IP 归属地广播监听器。
 *
 * 以 [GameAreaEnterEvent]（提示性事件）作为“进入游戏区”的信号：仅在玩家通过认证并进入
 * 游戏区后查询并广播，不会在等待区触发；同一连接只广播一次（事件不保证唯一，这里按 UUID 去重，
 * 断线时清理）。广播只发给已 attach 的游戏区玩家，避免向等待区/配置阶段的玩家直接写聊天包。
 */
class IpJoinBroadcastListener(
    private val api: HyperZoneApi,
    private val locationService: IpJoinLocationService,
    private val configProvider: () -> IpJoinBroadcastConfig,
    private val executor: Executor,
    private val logger: Logger = Logger.getLogger("hzl-ipjoin-broadcast"),
) {
    private val broadcastedPlayers = ConcurrentHashMap.newKeySet<UUID>()

    @Subscribe
    fun onGameAreaEnter(event: GameAreaEnterEvent) {
        val player = event.proxyPlayer
        val configError = configProvider().validationError()
        if (configError != null) {
            logger.warning("ipjoin-broadcast 配置无效，跳过进服广播：$configError")
            return
        }
        if (!broadcastedPlayers.add(player.uniqueId)) {
            return
        }

        val playerName = player.username
        val loginMethod = resolveLoginMethod(event.hyperZonePlayer)
        val registrationMethod = resolveBoundRegistrationMethod(event.hyperZonePlayer)
        val ip = player.remoteAddress.address?.hostAddress
        if (ip == null) {
            logger.warning("无法获取玩家 $playerName 的 IP 地址，将按未知归属地广播")
            broadcast(playerName, null, null, loginMethod, registrationMethod)
            return
        }

        CompletableFuture.supplyAsync({ locationService.lookup(ip) }, executor)
            .whenComplete { result, throwable ->
                if (throwable != null) {
                    logger.warning(
                        "玩家 $playerName 的 IP 归属地查询异常：${throwable.message ?: throwable.javaClass.simpleName}"
                    )
                    broadcast(playerName, ip, null, loginMethod, registrationMethod)
                    return@whenComplete
                }
                when (result) {
                    is IpJoinLocationResult.Found -> broadcast(playerName, ip, result.location, loginMethod, registrationMethod)
                    is IpJoinLocationResult.Failed -> {
                        logger.warning("玩家 $playerName 的 IP 归属地查询失败：${result.reason}")
                        broadcast(playerName, ip, null, loginMethod, registrationMethod)
                    }

                    null -> broadcast(playerName, ip, null, loginMethod, registrationMethod)
                }
            }
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        broadcastedPlayers.remove(event.player.uniqueId)
    }

    /**
     * 读取登录方式；凭证未提供时按渠道 ID 做保守回退。
     */
    private fun resolveLoginMethod(hyperZonePlayer: HyperZonePlayer): HyperZoneLoginMethod? {
        hyperZonePlayer.loginMethod?.let { return it }
        return when (hyperZonePlayer.authChannelId) {
            "offline" -> HyperZoneLoginMethod(HyperZoneLoginMethodKind.OFFLINE)
            "floodgate" -> HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL)
            else -> if (hyperZonePlayer.authChannelId.orEmpty().startsWith("nide8:")) {
                HyperZoneLoginMethod(HyperZoneLoginMethodKind.NIDE8)
            } else null
        }
    }

    /**
     * 仅当当前登录方式是“绑定登录”（与档案注册方式不同）时返回档案注册方式。
     */
    private fun resolveBoundRegistrationMethod(hyperZonePlayer: HyperZonePlayer): HyperZoneLoginMethod? {
        if (!BackendAttemptListOverrideRegistry.isBoundDifferentMethod(hyperZonePlayer)) return null
        return hyperZonePlayer.attachedUser?.registrationLoginMethod
    }

    private fun broadcast(
        playerName: String,
        ip: String?,
        location: String?,
        loginMethod: HyperZoneLoginMethod?,
        registrationMethod: HyperZoneLoginMethod?,
    ) {
        val recipients = api.proxy.allPlayers.filter { recipient ->
            api.hyperZonePlayers.getByPlayerOrNull(recipient)?.hasAttachedUser() == true
        }
        recipients.forEach { recipient ->
            recipient.sendMessage(
                IpJoinBroadcastMessages.broadcast(recipient, playerName, ip, location, loginMethod, registrationMethod)
            )
        }
    }
}
