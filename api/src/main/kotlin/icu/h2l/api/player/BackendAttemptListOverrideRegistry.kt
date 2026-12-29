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

import icu.h2l.api.db.User
import java.util.concurrent.ConcurrentHashMap

/**
 * 后端尝试列表覆盖的集中注册表。
 *
 * 配置不再集中在一个全局开关里：每个登录方式自己的配置（auth-yggd 各 entry 配置、
 * auth-floodgate.toml、auth-offline.toml、floodgate-gn.toml）各自持有 `enabled` 与
 * server 列表，并在加载/热重载时把「按当前配置读取规则」的 provider 注册到这里。
 *
 * 键：
 * - Yggdrasil：`authChannelId`（`yggdrasil:<entryId>`，不区分大小写）
 * - Floodgate：`floodgate-international` / `floodgate-netease`（按 loginMethod.kind 区分）
 * - 离线：`offline`
 *
 * 分流优先级：档案注册登录方式（[User.registrationLoginMethodKey]）优先于本次登录方式；
 * 历史档案没有注册方式记录时才回退到当前登录方式。
 */
object BackendAttemptListOverrideRegistry {
    data class Rule(
        val enabled: Boolean,
        val servers: List<String>,
    )

    private val providers = ConcurrentHashMap<String, () -> Rule?>()

    fun registerProvider(key: String, provider: () -> Rule?) {
        providers[key.trim().lowercase()] = provider
    }

    fun unregister(key: String) {
        providers.remove(key.trim().lowercase())
    }

    fun clearAll() {
        providers.clear()
    }

    /** 按登录方式与渠道 ID 计算配置键（用于本次登录或注册时记录）。 */
    fun keyFor(method: HyperZoneLoginMethod?, channelId: String? = null): String? {
        val channel = channelId?.trim()?.lowercase().orEmpty()
        if (channel.startsWith("yggdrasil:") || channel.startsWith("nide8:")) {
            return channel
        }
        return when (method?.kind) {
            HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL -> "floodgate-international"
            HyperZoneLoginMethodKind.FLOODGATE_NETEASE -> "floodgate-netease"
            HyperZoneLoginMethodKind.OFFLINE -> "offline"
            HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL,
            HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE,
            HyperZoneLoginMethodKind.NIDE8 -> channel.ifBlank { null }
            null -> channel.ifBlank { null }
        }
    }

    /** 当前本次登录方式的键（不含档案注册方式覆盖）。 */
    fun keyFor(hyperPlayer: HyperZonePlayer?): String? {
        if (hyperPlayer == null) return null
        return keyFor(hyperPlayer.loginMethod, hyperPlayer.authChannelId)
    }

    /** 档案注册登录方式的配置键；历史档案没有记录时回退解析注册登录方式。 */
    fun registrationKeyFor(user: User?): String? {
        user ?: return null
        user.registrationLoginMethodKey?.trim()?.lowercase()?.takeIf(String::isNotEmpty)?.let { return it }
        return keyFor(user.registrationLoginMethod)
    }

    /**
     * 分流实际使用的键：档案注册登录方式优先；旧档案缺少注册方式时回退本次登录方式。
     */
    fun effectiveKeyFor(hyperPlayer: HyperZonePlayer?): String? {
        if (hyperPlayer == null) return null
        return registrationKeyFor(hyperPlayer.attachedUser) ?: keyFor(hyperPlayer)
    }

    /**
     * 本次登录是否为“绑定登录”：当前登录方式与档案注册登录方式不同。
     * 仅用于进服广播决定是否附加显示档案注册方式。
     */
    fun isBoundDifferentMethod(hyperPlayer: HyperZonePlayer?): Boolean {
        if (hyperPlayer == null) return false
        val user = hyperPlayer.attachedUser ?: return false
        val registrationMethod = user.registrationLoginMethod ?: return false
        val registrationKey = registrationKeyFor(user)
        val currentKey = keyFor(hyperPlayer)
        if (registrationKey != null && currentKey != null) {
            return registrationKey != currentKey
        }
        val currentMethod = hyperPlayer.loginMethod ?: return false
        return registrationMethod != currentMethod
    }

    fun ruleFor(hyperPlayer: HyperZonePlayer?): Rule? {
        val key = effectiveKeyFor(hyperPlayer) ?: return null
        return providers[key]?.invoke()
    }

    /** 当前登录方式启用覆盖时返回清理后的非空 server 列表；否则 null（走原逻辑）。 */
    fun resolveServers(hyperPlayer: HyperZonePlayer?): List<String>? {
        val rule = ruleFor(hyperPlayer) ?: return null
        if (!rule.enabled) return null
        return normalize(rule.servers).ifEmpty { null }
    }

    /**
     * 该登录方式是否已显式配置为“不使用覆盖”（enabled=false 或 servers 为空）。
     * 此时应完全使用 Velocity 原生尝试列表，而不是回退到其它列表来源。
     */
    fun isExplicitlyDisabled(hyperPlayer: HyperZonePlayer?): Boolean {
        val rule = ruleFor(hyperPlayer) ?: return false
        return !rule.enabled || normalize(rule.servers).isEmpty()
    }

    private fun normalize(servers: List<String>): List<String> {
        return servers.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    }
}
