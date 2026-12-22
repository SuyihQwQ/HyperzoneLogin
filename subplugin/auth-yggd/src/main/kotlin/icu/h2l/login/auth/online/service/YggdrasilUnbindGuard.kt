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

package icu.h2l.login.auth.online.service

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 显式 `/unbind` 后的短期联动组自动绑定抑制。
 *
 * Yggdrasil 的 `linkGroups` 会在当前入口无直接绑定时，按同 UUID 查找组内其他入口的绑定
 * 并自动重新挂回原 User。玩家刚执行 `/unbind` 后若立刻重连，会被联动组自动绑回原档案，
 * 导致“解绑无效”。
 *
 * `YggdrasilHyperZoneCredential.unbind` 成功删除当前入口绑定后在此记录抑制标记（默认 30 分钟），
 * `YggdrasilCredentialService.findLinkedProfileId` 命中抑制时跳过联动组自动绑定；玩家可走
 * `/bindcode use`、`/rename`，或等待抑制过期。绑定/建档成功后清除标记。
 */
object YggdrasilUnbindGuard {
    private const val DEFAULT_TTL_MILLIS: Long = 30 * 60 * 1000L

    private val suppressedUntil = ConcurrentHashMap<String, Long>()

    fun suppress(entryId: String, uuid: UUID, ttlMillis: Long = DEFAULT_TTL_MILLIS) {
        val now = System.currentTimeMillis()
        pruneExpired(now)
        suppressedUntil[key(entryId, uuid)] = now + ttlMillis
    }

    fun isSuppressed(entryId: String, uuid: UUID): Boolean {
        val key = key(entryId, uuid)
        val now = System.currentTimeMillis()
        val expiresAt = suppressedUntil[key] ?: return false
        if (expiresAt <= now) {
            suppressedUntil.remove(key, expiresAt)
            return false
        }
        return true
    }

    fun clear(entryId: String, uuid: UUID) {
        suppressedUntil.remove(key(entryId, uuid))
    }

    fun clearAll() {
        suppressedUntil.clear()
    }

    private fun key(entryId: String, uuid: UUID): String = "${entryId.trim().lowercase()}:$uuid"

    private fun pruneExpired(now: Long) {
        suppressedUntil.entries.removeIf { now >= it.value }
    }
}
