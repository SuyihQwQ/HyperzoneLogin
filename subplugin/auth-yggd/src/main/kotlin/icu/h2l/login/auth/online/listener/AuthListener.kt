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

package icu.h2l.login.auth.online.listener

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.proxy.Player
import icu.h2l.api.event.auth.LoginHandleRequestEvent
import icu.h2l.api.event.auth.LoginHandleResult
import icu.h2l.api.event.connection.OpenStartAuthEvent
import icu.h2l.api.event.vServer.VServerJoinEvent
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.getChannel
import icu.h2l.login.auth.online.config.YggdrasilDebug
import icu.h2l.login.auth.online.iface.YggdrasilAuthFlow
import io.netty.channel.Channel
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

class AuthListener(
    private val yggdrasilAuthModule: YggdrasilAuthFlow
) {
    private val pendingContexts = ConcurrentHashMap<Channel, PendingAuthContext>()

    /**
     * 已完成过一次登录派发（无论成功或失败）的 channel。
     *
     * 阻塞认证失败/超时回落到等待区时，桥接进入认证服后会再次派发；
     * 若此前已完成过 Yggdrasil 验证，再跑一轮只会重复提示，甚至因网络抖动出现
     * “先通过后失败”的矛盾结果，因此自动重派发时直接跳过。
     * `/rename`、`/hzl re` 触发的重新派发（`outpre-rejoin`/`backend-auth-hold`）不受影响。
     */
    private val attemptedChannels = ConcurrentHashMap.newKeySet<Channel>()

    @Subscribe
    fun onOnlineAuth(event: OpenStartAuthEvent) {
        if (!event.isOnline) return

        pendingContexts[event.channel] = PendingAuthContext(
            username = event.userName,
            uuid = event.userUUID,
            serverId = event.serverId,
            playerIp = event.playerIp
        )
        yggdrasilAuthModule.startYggdrasilAuth(
            channel = event.channel,
            username = event.userName,
            uuid = event.userUUID,
            serverId = event.serverId,
            playerIp = event.playerIp
        )
        YggdrasilDebug.log {
            "[YggdrasilFlow] OnlineAuthEvent 收到，已提前启动验证，等待等待区进入后提交结果: addr=${event.channel}, user=${event.userName}"
        }
    }


    @Subscribe
    fun onLoginHandleRequest(event: LoginHandleRequestEvent) {
        if (!event.proxyPlayer.isOnlineMode) return
        if (event.hyperZonePlayer.hasAttachedUser()) return

        event.claim("auth-yggd:waiting-area") { context ->
            val channel = context.proxyPlayer.getChannel()
            val pending = pendingContexts[channel]
            if (pending == null) {
                return@claim CompletableFuture.completedFuture(
                    icu.h2l.api.event.auth.LoginHandleResult.failed("no pending yggdrasil context")
                )
            }
            // 阻塞认证回落到等待区后的自动重派发：本轮会话已经验证过一次，不再重复请求，
            // 避免重复提示以及“先通过、后失败”的矛盾结果。显式重试（/rename、/hzl re）仍会重新验证。
            if (context.metadata["mode"] != "backend" &&
                context.metadata["source"] == "onAuthServerJoined" &&
                channel in attemptedChannels
            ) {
                YggdrasilDebug.log {
                    "[YggdrasilFlow] 等待区自动重派发跳过重复验证: user=${pending.username}"
                }
                return@claim CompletableFuture.completedFuture(
                    LoginHandleResult.failed("yggdrasil auth already attempted for this session")
                )
            }
            attemptedChannels.add(channel)
            // 等待区重试（如 /hzl re、/rename 后重派发）：没有缓存结果且没有进行中的任务时重新发起验证。
            if (!yggdrasilAuthModule.hasPreparedAuthResult(channel) && !yggdrasilAuthModule.isAuthInFlight(channel)) {
                YggdrasilDebug.log {
                    "[YggdrasilFlow] 等待区重试，重新发起 Yggdrasil 验证: user=${pending.username}"
                }
                yggdrasilAuthModule.startYggdrasilAuth(
                    channel = channel,
                    username = pending.username,
                    uuid = pending.uuid,
                    serverId = pending.serverId,
                    playerIp = pending.playerIp
                )
            }
            val future = yggdrasilAuthModule.requestWaitingAreaAuth(context.proxyPlayer, context.session)
            context.cancelSignal.whenComplete { _, _ -> future.cancel(false) }
            future
        }
    }

    @Subscribe
    fun onVServerJoin(event: VServerJoinEvent) {
        onWaitingAreaJoin(event.proxyPlayer.getChannel(), event.proxyPlayer, event.hyperZonePlayer)
    }

    internal fun onWaitingAreaJoin(channel: Channel, proxyPlayer: Player, hyperZonePlayer: HyperZonePlayer) {
        if (!proxyPlayer.isOnlineMode) return
        if (hyperZonePlayer.hasAttachedUser()) return
        if (pendingContexts[channel] == null) {
            YggdrasilDebug.log { "[YggdrasilFlow] WaitingAreaJoin 未找到待验证上下文，跳过: addr=$channel" }
            return
        }

        YggdrasilDebug.log {
            "[YggdrasilFlow] WaitingAreaJoin 收到，注册等待区上下文: user=${proxyPlayer.username}"
        }
        yggdrasilAuthModule.registerWaitingAreaPlayer(proxyPlayer, hyperZonePlayer)
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        onDisconnect(event.player.getChannel(), event.player)
    }

    internal fun onDisconnect(channel: Channel, player: Player) {
        pendingContexts.remove(channel)
        attemptedChannels.remove(channel)
        yggdrasilAuthModule.clearPlayerCacheOnDisconnect(player)
    }
}

private data class PendingAuthContext(
    val username: String,
    val uuid: UUID,
    val serverId: String,
    val playerIp: String?
)
