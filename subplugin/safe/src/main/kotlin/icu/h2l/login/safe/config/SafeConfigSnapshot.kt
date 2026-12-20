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

package icu.h2l.login.safe.config

import icu.h2l.api.config.HZLConfig

/**
 * 运行时从 [HZLConfig] 缓存读取的 safe 配置快照。
 *
 * `@Comment` 的值是跨模块读取配置用的唯一 Comment id；因此 [SafeConfig] 中每个
 * 嵌套配置块都使用独立前缀，避免同 id 互相覆盖。`/hzl reload` 触发
 * [HZLConfig.reload] 后，本快照会立即读到新值。
 */
data class RateLimitSettings(
    val maxAttempts: Int,
    val windowSeconds: Int,
)

data class CooldownSettings(
    val enabled: Boolean,
    val triggerAttempts: Int,
    val windowSeconds: Int,
    val cooldownSeconds: Int,
)

data class StrictModeSettings(
    val enabled: Boolean,
    val triggerAttempts: Int,
    val windowSeconds: Int,
    val recoverAfterSeconds: Int,
)

data class UsernameSettings(
    val enable: Boolean,
    val minLength: Int,
    val maxLength: Int,
    val denyLeadingOrTrailingWhitespace: Boolean,
    val pattern: String,
)

data class ConcurrentLimitSettings(
    val enabled: Boolean,
    val max: Int,
)

data class BypassGuardSettings(
    val enabled: Boolean,
    val protectFloodgate: Boolean,
    val protectOnlineMode: Boolean,
    val floodgateNamePrefix: String,
)

data class SafeConfigSnapshot(
    val globalRateLimit: RateLimitSettings,
    val ipRateLimit: RateLimitSettings,
    val ipLimit: ConcurrentLimitSettings,
    val ipCooldown: CooldownSettings,
    val strictMode: StrictModeSettings,
    val strictGlobalRateLimit: RateLimitSettings,
    val strictIpRateLimit: RateLimitSettings,
    val authFailure: CooldownSettings,
    val username: UsernameSettings,
    val bypassGuard: BypassGuardSettings,
) {
    companion object {
        fun from(access: HZLConfig<*>?, defaults: SafeConfig = SafeConfig()): SafeConfigSnapshot {
            if (access == null) {
                return fromDefaults(defaults)
            }

            fun bool(id: String, fallback: Boolean): Boolean = access.get(id) as? Boolean ?: fallback
            fun int(id: String, fallback: Int): Int = (access.get(id) as? Number)?.toInt() ?: fallback
            fun string(id: String, fallback: String): String = access.get(id) as? String ?: fallback

            val d = defaults
            return SafeConfigSnapshot(
                globalRateLimit = RateLimitSettings(
                    maxAttempts = int("config.safe.global-rate-limit.max-attempts", d.globalRateLimit.maxAttempts),
                    windowSeconds = int("config.safe.global-rate-limit.window-seconds", d.globalRateLimit.windowSeconds),
                ),
                ipRateLimit = RateLimitSettings(
                    maxAttempts = int("config.safe.ip-rate-limit.max-attempts", d.ipRateLimit.maxAttempts),
                    windowSeconds = int("config.safe.ip-rate-limit.window-seconds", d.ipRateLimit.windowSeconds),
                ),
                ipLimit = ConcurrentLimitSettings(
                    enabled = bool("config.safe.ip-limit.enable", d.ipLimit.enable),
                    max = int("config.safe.ip-limit.max", d.ipLimit.max),
                ),
                ipCooldown = CooldownSettings(
                    enabled = bool("config.safe.ip-cooldown.enabled", d.ipCooldown.enabled),
                    triggerAttempts = int("config.safe.ip-cooldown.trigger-attempts", d.ipCooldown.triggerAttempts),
                    windowSeconds = int("config.safe.ip-cooldown.window-seconds", d.ipCooldown.windowSeconds),
                    cooldownSeconds = int("config.safe.ip-cooldown.cooldown-seconds", d.ipCooldown.cooldownSeconds),
                ),
                strictMode = StrictModeSettings(
                    enabled = bool("config.safe.strict-mode.enabled", d.strictMode.enabled),
                    triggerAttempts = int("config.safe.strict-mode.trigger-attempts", d.strictMode.triggerAttempts),
                    windowSeconds = int("config.safe.strict-mode.window-seconds", d.strictMode.windowSeconds),
                    recoverAfterSeconds = int("config.safe.strict-mode.recover-after", d.strictMode.recoverAfterSeconds),
                ),
                strictGlobalRateLimit = RateLimitSettings(
                    maxAttempts = int(
                        "config.safe.strict-mode.global-rate-limit.max-attempts",
                        d.strictMode.globalRateLimit.maxAttempts,
                    ),
                    windowSeconds = int(
                        "config.safe.strict-mode.global-rate-limit.window-seconds",
                        d.strictMode.globalRateLimit.windowSeconds,
                    ),
                ),
                strictIpRateLimit = RateLimitSettings(
                    maxAttempts = int(
                        "config.safe.strict-mode.ip-rate-limit.max-attempts",
                        d.strictMode.ipRateLimit.maxAttempts,
                    ),
                    windowSeconds = int(
                        "config.safe.strict-mode.ip-rate-limit.window-seconds",
                        d.strictMode.ipRateLimit.windowSeconds,
                    ),
                ),
                authFailure = CooldownSettings(
                    enabled = bool("config.safe.auth-failure.enabled", d.authFailure.enabled),
                    triggerAttempts = int("config.safe.auth-failure.trigger-attempts", d.authFailure.triggerAttempts),
                    windowSeconds = int("config.safe.auth-failure.window-seconds", d.authFailure.windowSeconds),
                    cooldownSeconds = int("config.safe.auth-failure.cooldown-seconds", d.authFailure.cooldownSeconds),
                ),
                username = UsernameSettings(
                    enable = bool("config.safe.username.enable", d.username.enable),
                    minLength = int("config.safe.username.min-length", d.username.minLength),
                    maxLength = int("config.safe.username.max-length", d.username.maxLength),
                    denyLeadingOrTrailingWhitespace = bool(
                        "config.safe.username.deny-whitespace",
                        d.username.denyLeadingOrTrailingWhitespace,
                    ),
                    pattern = string("config.safe.username.pattern", d.username.pattern),
                ),
                bypassGuard = BypassGuardSettings(
                    enabled = bool("config.safe.bypass-guard.enabled", d.bypassGuard.enabled),
                    protectFloodgate = bool("config.safe.bypass-guard.protect-floodgate", d.bypassGuard.protectFloodgate),
                    protectOnlineMode = bool("config.safe.bypass-guard.protect-online-mode", d.bypassGuard.protectOnlineMode),
                    floodgateNamePrefix = string(
                        "config.safe.bypass-guard.floodgate-name-prefix",
                        d.bypassGuard.floodgateNamePrefix,
                    ),
                ),
            )
        }

        fun fromDefaults(config: SafeConfig): SafeConfigSnapshot {
            return SafeConfigSnapshot(
                globalRateLimit = RateLimitSettings(config.globalRateLimit.maxAttempts, config.globalRateLimit.windowSeconds),
                ipRateLimit = RateLimitSettings(config.ipRateLimit.maxAttempts, config.ipRateLimit.windowSeconds),
                ipLimit = ConcurrentLimitSettings(config.ipLimit.enable, config.ipLimit.max),
                ipCooldown = CooldownSettings(
                    config.ipCooldown.enabled,
                    config.ipCooldown.triggerAttempts,
                    config.ipCooldown.windowSeconds,
                    config.ipCooldown.cooldownSeconds,
                ),
                strictMode = StrictModeSettings(
                    config.strictMode.enabled,
                    config.strictMode.triggerAttempts,
                    config.strictMode.windowSeconds,
                    config.strictMode.recoverAfterSeconds,
                ),
                strictGlobalRateLimit = RateLimitSettings(
                    config.strictMode.globalRateLimit.maxAttempts,
                    config.strictMode.globalRateLimit.windowSeconds,
                ),
                strictIpRateLimit = RateLimitSettings(
                    config.strictMode.ipRateLimit.maxAttempts,
                    config.strictMode.ipRateLimit.windowSeconds,
                ),
                authFailure = CooldownSettings(
                    config.authFailure.enabled,
                    config.authFailure.triggerAttempts,
                    config.authFailure.windowSeconds,
                    config.authFailure.cooldownSeconds,
                ),
                username = UsernameSettings(
                    config.username.enable,
                    config.username.minLength,
                    config.username.maxLength,
                    config.username.denyLeadingOrTrailingWhitespace,
                    config.username.pattern,
                ),
                bypassGuard = BypassGuardSettings(
                    config.bypassGuard.enabled,
                    config.bypassGuard.protectFloodgate,
                    config.bypassGuard.protectOnlineMode,
                    config.bypassGuard.floodgateNamePrefix,
                ),
            )
        }
    }
}

fun interface SafeSettingsProvider {
    fun current(): SafeConfigSnapshot
}

class HZLConfigSafeSettingsProvider(
    private val access: HZLConfig<*>?,
    private val defaults: SafeConfig = SafeConfig(),
) : SafeSettingsProvider {
    override fun current(): SafeConfigSnapshot = SafeConfigSnapshot.from(access, defaults)
}
