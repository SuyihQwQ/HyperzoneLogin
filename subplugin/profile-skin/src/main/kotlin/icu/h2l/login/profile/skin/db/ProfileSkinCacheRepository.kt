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

package icu.h2l.login.profile.skin.db

import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.login.profile.skin.api.db.ProfileSkinCacheTable
import icu.h2l.login.profile.skin.data.ProfileSkinSource
import icu.h2l.login.profile.skin.data.ProfileSkinTextures
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.util.*

data class ProfileSkinCacheRecord(
    val skinId: UUID,
    val sourceHash: String?,
    val sourceCacheEligible: Boolean?,
    val skinUrl: String?,
    val skinModel: String?,
    val textures: ProfileSkinTextures,
    val updatedAt: Long
)

internal fun isEligibleForSourceCache(record: ProfileSkinCacheRecord): Boolean {
    return record.sourceCacheEligible != false
}

/**
 * 一条缓存行是否可以继续作为「同来源共享缓存」复用。
 *
 * 只有同时具备来源哈希且未被标记为不可复用（`sourceCacheEligible != false`）的行才可复用；
 * 其它行（例如历史上持久化过的 fallback 行）只对单个 `skin_profile` 绑定有意义，解绑后即可清理。
 */
internal fun isReusableSourceCacheEntry(record: ProfileSkinCacheRecord): Boolean {
    return !record.sourceHash.isNullOrBlank() && isEligibleForSourceCache(record)
}

internal fun hasSourceChanged(
    existing: ProfileSkinCacheRecord,
    source: ProfileSkinSource?,
    sourceHash: String?
): Boolean {
    val newUrl = source?.skinUrl
    val newModel = source?.model

    if (newUrl.isNullOrBlank() && sourceHash.isNullOrBlank()) {
        return false
    }

    if (source != null && sourceHash != existing.sourceHash) {
        return true
    }

    if (!newUrl.isNullOrBlank() && newUrl != existing.skinUrl) {
        return true
    }

    if (!newModel.isNullOrBlank() && newModel != existing.skinModel) {
        return true
    }

    return false
}

internal fun hasTexturesChanged(
    existing: ProfileSkinCacheRecord,
    textures: ProfileSkinTextures
): Boolean {
    return existing.textures.value != textures.value || existing.textures.signature != textures.signature
}

internal fun hasSourceCacheEligibilityChanged(
    existing: ProfileSkinCacheRecord,
    sourceCacheEligible: Boolean
): Boolean {
    return existing.sourceCacheEligible != sourceCacheEligible
}

internal fun shouldSkipSave(
    existing: ProfileSkinCacheRecord?,
    source: ProfileSkinSource?,
    textures: ProfileSkinTextures,
    sourceHash: String?,
    sourceCacheEligible: Boolean
): Boolean {
    if (existing == null) {
        return false
    }
    return !hasSourceChanged(existing, source, sourceHash)
            && !hasTexturesChanged(existing, textures)
            && !hasSourceCacheEligibilityChanged(existing, sourceCacheEligible)
}

internal fun shouldUseSharedCacheEntry(sourceHash: String?, sourceCacheEligible: Boolean): Boolean {
    return sourceCacheEligible && !sourceHash.isNullOrBlank()
}

/**
 * `skin_cache` 单表 CRUD 访问层。
 *
 * 所有写操作都只做一件事：
 * - [create] 只插入，主键冲突或数据库异常直接抛出，不会静默降级；
 * - [update] 只更新，目标行不存在或数据库异常直接抛出，不会改成插入；
 * - [deleteBySkinId] 只删除指定行。
 *
 * 「先查询再选择 create / update」以及跨表绑定编排由调用方（service 层）显式完成，
 * 参见 AGENT.MD §11 / §12。
 */
class ProfileSkinCacheRepository(
    private val databaseManager: HyperZoneDatabaseManager,
    private val cacheTable: ProfileSkinCacheTable
) {
    fun findBySkinId(skinId: UUID): ProfileSkinCacheRecord? {
        return databaseManager.executeTransaction {
            cacheTable.selectAll().where { cacheTable.id eq skinId }
                .limit(1)
                .map(::toCacheRecord)
                .firstOrNull()
        }
    }

    /**
     * 按来源哈希查找可复用的来源缓存行（最新的 `updated_at`）。
     */
    fun findBySourceHash(sourceHash: String): ProfileSkinCacheRecord? {
        return databaseManager.executeTransaction {
            cacheTable.selectAll().where { cacheTable.sourceHash eq sourceHash }
                .map(::toCacheRecord)
                .filter(::isEligibleForSourceCache)
                .maxByOrNull(ProfileSkinCacheRecord::updatedAt)
        }
    }

    /**
     * 按来源哈希查找任意一行（不区分 `source_cache_eligible`），用于写入前判断是否应更新既有行。
     */
    fun findLatestBySourceHash(sourceHash: String): ProfileSkinCacheRecord? {
        return databaseManager.executeTransaction {
            cacheTable.selectAll().where { cacheTable.sourceHash eq sourceHash }
                .map(::toCacheRecord)
                .maxByOrNull(ProfileSkinCacheRecord::updatedAt)
        }
    }

    /**
     * 读取全部缓存行，供孤儿清理与测试使用。
     */
    fun findAll(): List<ProfileSkinCacheRecord> {
        return databaseManager.executeTransaction {
            cacheTable.selectAll().map(::toCacheRecord)
        }
    }

    /**
     * 仅插入一条缓存行。已存在相同主键时由数据库报错，不覆盖既有行。
     */
    fun create(record: ProfileSkinCacheRecord): ProfileSkinCacheRecord {
        databaseManager.executeTransaction {
            cacheTable.insert {
                it[cacheTable.id] = record.skinId
                it[cacheTable.sourceHash] = record.sourceHash
                it[cacheTable.sourceCacheEligible] = record.sourceCacheEligible
                it[cacheTable.skinUrl] = record.skinUrl
                it[cacheTable.skinModel] = record.skinModel
                it[cacheTable.textureValue] = record.textures.value
                it[cacheTable.textureSignature] = record.textures.signature
                it[cacheTable.updatedAt] = record.updatedAt
            }
        }
        return record
    }

    /**
     * 仅更新已存在的缓存行；目标行不存在时抛 [IllegalStateException]。
     */
    fun update(record: ProfileSkinCacheRecord): ProfileSkinCacheRecord {
        val updatedRows = databaseManager.executeTransaction {
            cacheTable.update({ cacheTable.id eq record.skinId }) {
                it[cacheTable.sourceHash] = record.sourceHash
                it[cacheTable.sourceCacheEligible] = record.sourceCacheEligible
                it[cacheTable.skinUrl] = record.skinUrl
                it[cacheTable.skinModel] = record.skinModel
                it[cacheTable.textureValue] = record.textures.value
                it[cacheTable.textureSignature] = record.textures.signature
                it[cacheTable.updatedAt] = record.updatedAt
            }
        }
        check(updatedRows > 0) {
            "skin_cache row not found for update: ${record.skinId}"
        }
        return record
    }

    /**
     * 删除指定缓存行；返回是否实际删除了行。
     */
    fun deleteBySkinId(skinId: UUID): Boolean {
        return databaseManager.executeTransaction {
            cacheTable.deleteWhere { cacheTable.id eq skinId } > 0
        }
    }

    private fun toCacheRecord(row: ResultRow): ProfileSkinCacheRecord {
        return ProfileSkinCacheRecord(
            skinId = row[cacheTable.id],
            sourceHash = row[cacheTable.sourceHash],
            sourceCacheEligible = row[cacheTable.sourceCacheEligible],
            skinUrl = row[cacheTable.skinUrl],
            skinModel = row[cacheTable.skinModel],
            textures = ProfileSkinTextures(
                value = row[cacheTable.textureValue],
                signature = row[cacheTable.textureSignature]
            ),
            updatedAt = row[cacheTable.updatedAt]
        )
    }
}
