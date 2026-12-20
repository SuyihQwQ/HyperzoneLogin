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

package icu.h2l.login.safe.listener

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import icu.h2l.api.event.connection.OpenPreLoginEvent
import icu.h2l.api.player.getChannel
import icu.h2l.login.safe.config.SafeConfig
import icu.h2l.login.safe.config.SafeConfigSnapshot
import icu.h2l.login.safe.service.ConnectionRateLimiter
import icu.h2l.login.safe.service.EntryGuard
import icu.h2l.login.safe.service.GuardedChannels
import icu.h2l.login.safe.service.IpCooldownManager
import icu.h2l.login.safe.service.IpConcurrentOnlineGuard
import icu.h2l.login.safe.service.StrictModeController
import icu.h2l.login.safe.service.UsernameValidator
import io.netty.channel.ChannelFutureListener

class PreLoginGuardListener(
    private val entryGuard: EntryGuard,
    private val guardedChannels: GuardedChannels,
    private val ipConcurrentGuard: IpConcurrentOnlineGuard,
) {
    constructor(
        config: SafeConfig,
        globalRateLimiter: ConnectionRateLimiter,
        ipRateLimiter: ConnectionRateLimiter,
        strictGlobalRateLimiter: ConnectionRateLimiter,
        strictIpRateLimiter: ConnectionRateLimiter,
        ipCooldownManager: IpCooldownManager,
        authFailureCooldownManager: IpCooldownManager,
        strictModeController: StrictModeController,
        usernameValidator: UsernameValidator,
        ipConcurrentGuard: IpConcurrentOnlineGuard,
    ) : this(
        entryGuard = EntryGuard(
            settings = { SafeConfigSnapshot.fromDefaults(config) },
            globalRateLimiter = globalRateLimiter,
            ipRateLimiter = ipRateLimiter,
            strictGlobalRateLimiter = strictGlobalRateLimiter,
            strictIpRateLimiter = strictIpRateLimiter,
            ipCooldownManager = ipCooldownManager,
            authFailureCooldownManager = authFailureCooldownManager,
            strictModeController = strictModeController,
            usernameValidator = usernameValidator,
            ipConcurrentGuard = ipConcurrentGuard,
        ),
        guardedChannels = GuardedChannels(),
        ipConcurrentGuard = ipConcurrentGuard,
    )

    @Subscribe(priority = Short.MAX_VALUE)
    fun onOpenPreLogin(event: OpenPreLoginEvent) {
        if (!event.allow) {
            return
        }

        val channel = event.channel
        val channelId = channel.id().asLongText()
        guardedChannels.mark(channelId)

        when (val decision = entryGuard.evaluatePreLogin(
            userName = event.userName,
            ip = event.playerIp,
            channelId = channelId,
            channel = channel,
        )) {
            is EntryGuard.GuardDecision.Allowed -> {
                // 预登录阶段失败时不一定触发 DisconnectEvent（玩家对象可能尚未创建）；
                // guard 自身也会监听 channel 关闭释放槽位，这里同时清理已防护标记。
                channel.closeFuture().addListener(ChannelFutureListener { _ ->
                    ipConcurrentGuard.release(channelId)
                    guardedChannels.remove(channelId)
                })
            }

            is EntryGuard.GuardDecision.Denied -> {
                event.allow = false
                event.disconnectMessage = decision.message
                ipConcurrentGuard.release(channelId)
                guardedChannels.remove(channelId)
            }
        }
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        val channelId = try {
            event.player.getChannel().id().asLongText()
        } catch (_: Throwable) {
            return
        }
        // 释放该连接在 ipConcurrentGuard 中占用的并发槽位（release 幂等）。
        ipConcurrentGuard.release(channelId)
        guardedChannels.remove(channelId)
    }
}
