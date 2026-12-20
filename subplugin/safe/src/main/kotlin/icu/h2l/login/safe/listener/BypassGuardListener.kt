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

import com.velocitypowered.api.event.ResultedEvent
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.connection.LoginEvent
import com.velocitypowered.api.proxy.Player
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.player.getChannel
import icu.h2l.login.safe.config.BypassGuardSettings
import icu.h2l.login.safe.config.SafeSettingsProvider
import icu.h2l.login.safe.service.EntryGuard
import icu.h2l.login.safe.service.GuardedChannels
import icu.h2l.login.safe.service.IpConcurrentOnlineGuard
import io.netty.channel.Channel

/**
 * 对绕过 `OpenPreLoginEvent` 的 Floodgate / 在线模式连接做兜底入口防护。
 *
 * Floodgate 渠道可能跳过 HZL 自订的预登录事件；此监听器在 `LoginEvent` 阶段识别：
 * - Floodgate：`HyperZonePlayer.authChannelId == "floodgate"`、Floodgate 格式 UUID
 *   （mostSignificantBits == 0）或可配置的玩家名前缀；
 * - 在线模式：`HyperZonePlayer.isOnlinePlayer` 或 `Player.isOnlineMode`。
 *
 * 若该连接此前已经过 `OpenPreLoginEvent` 防护（由 [GuardedChannels] 记录），则跳过，
 * 避免重复计数。命中保护对象后执行与正常入口一致的冷却/限流/strict/并发检查，
 * 拒绝时通过 `LoginEvent` 的 denied 结果返回 i18n 消息。
 */
class BypassGuardListener(
    private val playerAccessor: HyperZonePlayerAccessor,
    private val guardedChannels: GuardedChannels,
    private val entryGuard: EntryGuard,
    private val settings: SafeSettingsProvider,
    private val ipConcurrentGuard: IpConcurrentOnlineGuard,
    private val channelIdProvider: (Player) -> String = { player ->
        runCatching { player.getChannel().id().asLongText() }.getOrElse { player.uniqueId.toString() }
    },
    private val ipProvider: (Player) -> String = { player ->
        player.remoteAddress.address?.hostAddress ?: player.remoteAddress.hostString
    },
    private val channelProvider: (Player) -> Channel? = { player ->
        runCatching { player.getChannel() }.getOrNull()
    },
) {
    private fun channelIdOf(player: Player, channel: Channel?): String {
        return runCatching { channelIdProvider(player) }.getOrElse {
            channel?.id()?.asLongText()
                ?: runCatching { player.uniqueId.toString() }.getOrDefault("unknown")
        }
    }

    @Subscribe
    fun onLogin(event: LoginEvent) {
        val player = event.player
        val bypass = settings.current().bypassGuard
        if (!bypass.enabled) {
            return
        }

        val channel = runCatching { channelProvider(player) }.getOrNull()
        val channelId = channelIdOf(player, channel)
        if (guardedChannels.isGuarded(channelId)) {
            return
        }

        val hyperPlayer = playerAccessor.getByPlayerOrNull(player)
        val floodgate = isFloodgate(player, hyperPlayer, bypass)
        val onlineMode = isOnlineMode(player, hyperPlayer)
        val shouldProtect = (floodgate && bypass.protectFloodgate) ||
            (onlineMode && bypass.protectOnlineMode)
        if (!shouldProtect) {
            return
        }

        guardedChannels.mark(channelId)
        when (val decision = entryGuard.evaluateBypass(
            ip = ipProvider(player),
            channelId = channelId,
            source = player,
            channel = channel,
        )) {
            is EntryGuard.GuardDecision.Allowed -> {
                // guard 会自动监听 channel 关闭释放槽位；这里同时清理 guardedChannels，
                // 防止绕过路径在 DisconnectEvent 缺失/异常时残留标记与槽位。
                channel?.closeFuture()?.addListener { _ ->
                    ipConcurrentGuard.release(channelId)
                    guardedChannels.remove(channelId)
                }
            }

            is EntryGuard.GuardDecision.Denied -> {
                ipConcurrentGuard.release(channelId)
                guardedChannels.remove(channelId)
                event.setResult(ResultedEvent.ComponentResult.denied(decision.message))
            }
        }
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        val channel = runCatching { channelProvider(event.player) }.getOrNull()
        val channelId = channelIdOf(event.player, channel)
        ipConcurrentGuard.release(channelId)
        guardedChannels.remove(channelId)
    }

    internal fun isFloodgate(
        player: Player,
        hyperPlayer: HyperZonePlayer?,
        bypass: BypassGuardSettings,
    ): Boolean {
        if (hyperPlayer?.authChannelId == FLOODGATE_CHANNEL_ID) {
            return true
        }
        if (player.uniqueId.mostSignificantBits == 0L) {
            return true
        }
        val prefix = bypass.floodgateNamePrefix
        return prefix.isNotBlank() && player.username.startsWith(prefix)
    }

    internal fun isOnlineMode(player: Player, hyperPlayer: HyperZonePlayer?): Boolean {
        return hyperPlayer?.isOnlinePlayer == true || player.isOnlineMode
    }

    companion object {
        private const val FLOODGATE_CHANNEL_ID = "floodgate"
    }
}
