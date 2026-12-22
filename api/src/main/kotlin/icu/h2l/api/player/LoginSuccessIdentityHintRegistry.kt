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

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 等待区身份不一致重连时的短期身份提示。
 *
 * 当等待区 attach 后活动 IGP 与客户端已收到的 `loginSuccessIdentity` 不一致时，核心会断开并
 * 提示玩家重连；重连后的下一次等待区桥接登录需要知道“这次连接应使用哪个正式身份”。
 * 对离线 `/rename` 等无法按原登录名预解析的场景，仅靠名称查询找不到新档案，因此在重连前
 * 记录 `原登录 UUID -> 目标活动 IGP` 的短期提示（默认 5 分钟），下次桥接 success 前优先采用。
 *
 * 提示仅按原登录 UUID 命中，并在正常进入目标服后清除；不参与认证/绑定判定。
 */
object LoginSuccessIdentityHintRegistry {
    private const val DEFAULT_TTL_MILLIS: Long = 5 * 60 * 1000L

    private data class Hint(
        val identity: ClientLoginIdentity,
        val expiresAt: Long,
    )

    private val hints = ConcurrentHashMap<UUID, Hint>()

    fun remember(
        loginUuid: UUID,
        identity: ClientLoginIdentity,
        ttlMillis: Long = DEFAULT_TTL_MILLIS,
    ) {
        val now = System.currentTimeMillis()
        pruneExpired(now)
        hints[loginUuid] = Hint(identity, now + ttlMillis)
    }

    fun peek(loginUuid: UUID): ClientLoginIdentity? {
        val now = System.currentTimeMillis()
        val hint = hints[loginUuid] ?: return null
        if (hint.expiresAt <= now) {
            hints.remove(loginUuid, hint)
            return null
        }
        return hint.identity
    }

    fun clear(loginUuid: UUID) {
        hints.remove(loginUuid)
    }

    fun clearAll() {
        hints.clear()
    }

    private fun pruneExpired(now: Long) {
        hints.entries.removeIf { now >= it.value.expiresAt }
    }
}
