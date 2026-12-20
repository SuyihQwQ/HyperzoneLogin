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

package icu.h2l.login.safe.service

import com.velocitypowered.api.command.CommandSource
import icu.h2l.login.safe.SafeMessages
import icu.h2l.login.safe.config.SafeConfigSnapshot
import icu.h2l.login.safe.config.SafeSettingsProvider
import io.netty.channel.Channel
import net.kyori.adventure.text.Component
import java.util.logging.Logger

/**
 * 入口防护决策器：把限流、冷却、strict 模式与并发槽位检查集中在一处。
 *
 * - [evaluatePreLogin]：`OpenPreLoginEvent` 路径，先做用户名校验，再做通用检查；
 * - [evaluateBypass]：绕过 `OpenPreLoginEvent` 的 Floodgate/在线模式连接兜底路径，
 *   跳过用户名校验（Floodgate 名称可能带前缀），其余检查与正常入口一致。
 *
 * 所有配置在每次判定时从 [settings] 读取，配置热重载后立即生效。
 */
class EntryGuard(
    private val settings: SafeSettingsProvider,
    private val globalRateLimiter: ConnectionRateLimiter,
    private val ipRateLimiter: ConnectionRateLimiter,
    private val strictGlobalRateLimiter: ConnectionRateLimiter,
    private val strictIpRateLimiter: ConnectionRateLimiter,
    private val ipCooldownManager: IpCooldownManager,
    private val authFailureCooldownManager: IpCooldownManager,
    private val strictModeController: StrictModeController,
    private val usernameValidator: UsernameValidator,
    private val ipConcurrentGuard: IpConcurrentOnlineGuard,
    private val logger: Logger? = null,
) {
    sealed interface GuardDecision {
        data object Allowed : GuardDecision
        data class Denied(val message: Component) : GuardDecision
    }

    fun evaluatePreLogin(
        userName: String,
        ip: String,
        channelId: String,
        source: CommandSource? = null,
        channel: Channel? = null,
    ): GuardDecision {
        val snapshot = settings.current()
        usernameValidator.validate(userName, source)?.let { reason ->
            return GuardDecision.Denied(SafeMessages.entryRejected(reason, source))
        }
        return evaluateCommon(snapshot, ip, channelId, source, channel)
    }

    fun evaluateBypass(
        ip: String,
        channelId: String,
        source: CommandSource? = null,
        channel: Channel? = null,
    ): GuardDecision {
        return evaluateCommon(settings.current(), ip, channelId, source, channel)
    }

    private fun evaluateCommon(
        snapshot: SafeConfigSnapshot,
        ip: String,
        channelId: String,
        source: CommandSource?,
        channel: Channel?,
    ): GuardDecision {
        val normalizedIp = SafeIpUtil.normalize(ip)
        authFailureCooldownManager.getCooldownState(normalizedIp)?.let { cooldown ->
            return GuardDecision.Denied(SafeMessages.authFailureCooldown(cooldown.remainingSeconds, source))
        }

        ipCooldownManager.getCooldownState(normalizedIp)?.let { cooldown ->
            return GuardDecision.Denied(SafeMessages.ipCooldown(cooldown.remainingSeconds, source))
        }

        val strictMode = strictModeController.recordAttemptAndGetState()
        val activeGlobalLimiter = if (strictMode.active) strictGlobalRateLimiter else globalRateLimiter
        val activeIpRateLimiter = if (strictMode.active) strictIpRateLimiter else ipRateLimiter

        if (!activeGlobalLimiter.tryAcquire(ConnectionRateLimiter.GLOBAL_KEY)) {
            ipCooldownManager.recordViolation(normalizedIp)
            return GuardDecision.Denied(SafeMessages.globalRateLimited(strictMode.active, source))
        }

        if (!activeIpRateLimiter.tryAcquire(normalizedIp)) {
            val cooldown = ipCooldownManager.recordViolation(normalizedIp)
            if (cooldown != null) {
                return GuardDecision.Denied(SafeMessages.ipRateLimited(cooldown.remainingSeconds, source))
            }
            return GuardDecision.Denied(
                if (strictMode.active) {
                    SafeMessages.ipRateLimitedStrict(source)
                } else {
                    SafeMessages.ipRateLimited(null, source)
                }
            )
        }

        // 同 IP 同时在线限额：在所有前置检查通过后才占用一个并发槽位。
        // 传入 channel 后由 guard 监听关闭自动释放；即使 DisconnectEvent 未触发/异常也不会残留计数。
        if (!ipConcurrentGuard.tryReserve(normalizedIp, channelId, channel)) {
            logger?.info {
                "Safe 同 IP 并发上限拒绝: ip=$normalizedIp max=${snapshot.ipLimit.max} " +
                    "channelId=$channelId current=${ipConcurrentGuard.currentCount(normalizedIp)} " +
                    "totalReserved=${ipConcurrentGuard.totalReserved()}"
            }
            return GuardDecision.Denied(SafeMessages.ipConcurrentLimitReached(snapshot.ipLimit.max, source))
        }

        return GuardDecision.Allowed
    }
}
