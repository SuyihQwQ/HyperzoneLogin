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

    fun keyFor(hyperPlayer: HyperZonePlayer?): String? {
        if (hyperPlayer == null) return null
        val channelId = hyperPlayer.authChannelId?.trim()?.lowercase().orEmpty()
        if (channelId.startsWith("yggdrasil:")) {
            return channelId
        }
        return when (hyperPlayer.loginMethod?.kind) {
            HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL -> "floodgate-international"
            HyperZoneLoginMethodKind.FLOODGATE_NETEASE -> "floodgate-netease"
            HyperZoneLoginMethodKind.OFFLINE -> "offline"
            HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL,
            HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE -> channelId.ifBlank { null }
            null -> channelId.ifBlank { null }
        }
    }

    fun ruleFor(hyperPlayer: HyperZonePlayer?): Rule? {
        val key = keyFor(hyperPlayer) ?: return null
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
