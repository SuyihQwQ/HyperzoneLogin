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

package icu.h2l.login.profile.skin.service

import icu.h2l.api.log.warn
import icu.h2l.login.profile.skin.db.ProfileSkinCacheRepository
import icu.h2l.login.profile.skin.db.ProfileSkinProfileRepository
import icu.h2l.login.profile.skin.db.isReusableSourceCacheEntry
import java.util.*

/**
 * 跨 `skin_profile` / `skin_cache` 两张表的绑定编排与孤儿缓存清理。
 *
 * 本类只负责「绑定关系 + 其引用的缓存生命周期」：
 * - [bind] / [unbind] 显式查询后选择 create / update / delete；
 * - 替换或删除绑定后，调用 [cleanupIfOrphan] 清理不再被引用的非共享缓存行；
 * - [cleanupOrphanCacheRows] 用于启动/维护期的孤儿行清理（共享来源缓存按保留期淘汰）。
 *
 * 具体的 `skin_cache` / `skin_profile` 单表 CRUD 仍由各自 repository 承担。
 */
class ProfileSkinBindingService(
    private val profileRepository: ProfileSkinProfileRepository,
    private val cacheRepository: ProfileSkinCacheRepository
) {
    fun findSkinId(userUUID: UUID): UUID? {
        return profileRepository.findSkinIdByProfileId(userUUID)
    }

    /**
     * 将 user 绑定到指定已持久化的 skinId。
     *
     * 先查询当前绑定：
     * - 已相同：直接成功；
     * - 不存在：调用 `createBinding` 插入；
     * - 已存在且不同：调用 `updateBinding` 更新，成功后尝试清理旧皮肤缓存。
     *
     * 返回 `false` 表示绑定未写入（调用方不得认为绑定成功）。
     */
    fun bind(userUUID: UUID, skinId: UUID): Boolean {
        val existingSkinId = profileRepository.findSkinIdByProfileId(userUUID)
        if (existingSkinId == skinId) {
            return true
        }

        val success = if (existingSkinId == null) {
            profileRepository.createBinding(userUUID, skinId)
        } else {
            profileRepository.updateBinding(userUUID, skinId)
        }
        if (!success) {
            return false
        }

        if (existingSkinId != null) {
            cleanupIfOrphanSafely(existingSkinId)
        }
        return true
    }

    /**
     * 删除 user 的皮肤绑定，并在旧缓存行不再被引用时清理它。
     *
     * 返回 `false` 表示原本不存在绑定或删除失败。
     */
    fun unbind(userUUID: UUID): Boolean {
        val existingSkinId = profileRepository.findSkinIdByProfileId(userUUID) ?: return false
        if (!profileRepository.deleteBinding(userUUID)) {
            return false
        }
        cleanupIfOrphanSafely(existingSkinId)
        return true
    }

    /**
     * 把 source User 的皮肤绑定迁移到 target User。
     *
     * - source 没有绑定：视为无需迁移，返回 `true`；
     * - target 没有绑定：调用 `moveBinding` 直接移动；
     * - target 已有绑定：保留 target，删除 source 的重复关联，并清理 source 旧皮肤缓存。
     *
     * 返回 `false` 表示数据库写入失败。
     */
    fun migrateUserBindings(sourceUserUUID: UUID, targetUserUUID: UUID): Boolean {
        if (sourceUserUUID == targetUserUUID) {
            return true
        }

        val sourceSkinId = profileRepository.findSkinIdByProfileId(sourceUserUUID) ?: return true
        val targetSkinId = profileRepository.findSkinIdByProfileId(targetUserUUID)
        val success = if (targetSkinId == null) {
            profileRepository.moveBinding(sourceUserUUID, targetUserUUID)
        } else {
            warn {
                "皮肤合并：目标 User $targetUserUUID 已有皮肤关联，删除源 User $sourceUserUUID 的重复关联"
            }
            profileRepository.deleteBinding(sourceUserUUID)
        }
        if (!success) {
            return false
        }

        if (targetSkinId != null) {
            cleanupIfOrphanSafely(sourceSkinId)
        }
        return true
    }

    /**
     * 若 skinId 已不再被任何 `skin_profile` 引用，且不是可复用的来源缓存行，则删除对应 `skin_cache` 行。
     *
     * 可复用的来源缓存行（带 sourceHash 且 `sourceCacheEligible != false`）即使暂时没有 profile 引用也保留，
     * 供同来源玩家直接命中；它们的无限增长由 [cleanupOrphanCacheRows] 的保留期策略控制。
     *
     * @return 是否实际删除了缓存行
     */
    fun cleanupIfOrphan(skinId: UUID): Boolean {
        if (profileRepository.existsBindingForSkin(skinId)) {
            return false
        }
        val record = cacheRepository.findBySkinId(skinId) ?: return false
        if (isReusableSourceCacheEntry(record)) {
            return false
        }
        return cacheRepository.deleteBySkinId(skinId)
    }

    /**
     * 启动/维护期孤儿缓存清理。
     *
     * 规则：
     * 1. 被任意 `skin_profile` 引用的缓存行永不删除；
     * 2. 未被引用且不可复用的行（无 sourceHash 或 `sourceCacheEligible == false`）立即删除；
     * 3. 未被引用的可复用来源缓存行，在 [retentionDays] > 0 且 `updatedAt` 早于保留期时删除；
     *    [retentionDays] <= 0 时不按时间淘汰。
     *
     * @return 实际删除的缓存行数量
     */
    fun cleanupOrphanCacheRows(
        retentionDays: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): Int {
        val referencedSkinIds = profileRepository.findAllBindings().values.toSet()
        val records = cacheRepository.findAll()
        val cutoff = if (retentionDays > 0) {
            nowMillis - retentionDays.toLong() * MILLIS_PER_DAY
        } else {
            Long.MIN_VALUE
        }

        var deleted = 0
        for (record in records) {
            if (record.skinId in referencedSkinIds) {
                continue
            }
            val reusable = isReusableSourceCacheEntry(record)
            val expired = retentionDays > 0 && record.updatedAt < cutoff
            if (!reusable || expired) {
                if (cacheRepository.deleteBySkinId(record.skinId)) {
                    deleted++
                }
            }
        }
        return deleted
    }

    private fun cleanupIfOrphanSafely(skinId: UUID) {
        runCatching { cleanupIfOrphan(skinId) }.onFailure { throwable ->
            warn { "清理孤儿皮肤缓存失败: skin=$skinId, reason=${throwable.message}" }
        }
    }

    private companion object {
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
    }
}
