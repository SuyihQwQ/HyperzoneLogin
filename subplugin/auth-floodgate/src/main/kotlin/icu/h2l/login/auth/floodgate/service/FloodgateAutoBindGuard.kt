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

package icu.h2l.login.auth.floodgate.service

import java.util.concurrent.ConcurrentHashMap

/**
 * 显式 `/unbind` 后的短期自动绑定抑制。
 *
 * Floodgate 的 `auto-bind-linked-uuid` 会在 XUID 无绑定时，按 Floodgate UUID 匹配已有
 * InGameProfile 并自动重新绑定到原 User。玩家刚执行 `/unbind` 后若立刻重连，会被这条
 * 自动绑定重新挂回原档案，导致“解绑无效”。
 *
 * `FloodgateHyperZoneCredential.unbind` 成功删除 XUID 绑定后在此记录抑制标记（默认 30 分钟），
 * `FloodgateAuthService.tryAutoBindLinkedProfile` 命中抑制时跳过自动绑定；玩家可通过
 * `/bindcode use` 绑定新档案、`/rename` 建档，或等待抑制过期后再走自动绑定。
 * 绑定/建档成功后清除标记。
 */
object FloodgateAutoBindGuard {
    private const val DEFAULT_TTL_MILLIS: Long = 30 * 60 * 1000L

    private val suppressedUntil = ConcurrentHashMap<Long, Long>()

    fun suppress(xuid: Long, ttlMillis: Long = DEFAULT_TTL_MILLIS) {
        val now = System.currentTimeMillis()
        pruneExpired(now)
        suppressedUntil[xuid] = now + ttlMillis
    }

    fun isSuppressed(xuid: Long): Boolean {
        val now = System.currentTimeMillis()
        val expiresAt = suppressedUntil[xuid] ?: return false
        if (expiresAt <= now) {
            suppressedUntil.remove(xuid, expiresAt)
            return false
        }
        return true
    }

    fun clear(xuid: Long) {
        suppressedUntil.remove(xuid)
    }

    fun clearAll() {
        suppressedUntil.clear()
    }

    private fun pruneExpired(now: Long) {
        suppressedUntil.entries.removeIf { now >= it.value }
    }
}
