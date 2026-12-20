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
import icu.h2l.api.log.warn
import icu.h2l.login.profile.skin.api.db.ProfileSkinUserTable
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.util.*

/**
 * `skin_profile` 单表 CRUD 访问层。
 *
 * 每个写方法都只执行一种操作：`createBinding` 只插入、`updateBinding`/`moveBinding` 只更新、
 * `deleteBinding` 只删除；不存在隐式 upsert，也不会自动在插入/更新之间切换。
 * 跨表绑定编排与孤儿 `skin_cache` 清理由 service 层完成。
 */
class ProfileSkinProfileRepository(
    private val databaseManager: HyperZoneDatabaseManager,
    private val userTable: ProfileSkinUserTable
) {
    fun findSkinIdByProfileId(userUUID: UUID): UUID? {
        return databaseManager.executeTransaction {
            userTable.selectAll().where { userTable.userUUID eq userUUID }
                .limit(1)
                .map { row -> row[userTable.skinId] }
                .firstOrNull()
        }
    }

    /**
     * 读取全部 `user_uuid -> skin_id` 关联。
     */
    fun findAllBindings(): Map<UUID, UUID> {
        return databaseManager.executeTransaction {
            userTable.selectAll().associate { row ->
                row[userTable.userUUID] to row[userTable.skinId]
            }
        }
    }

    /**
     * 是否存在指向指定皮肤缓存行的 profile 关联。
     */
    fun existsBindingForSkin(skinId: UUID): Boolean {
        return databaseManager.executeTransaction {
            userTable.selectAll().where { userTable.skinId eq skinId }
                .limit(1)
                .count() > 0L
        }
    }

    /**
     * 仅插入一条新的 profile 绑定；目标 user 已有绑定时返回 `false`（不覆盖既有行）。
     */
    fun createBinding(userUUID: UUID, skinId: UUID): Boolean {
        return try {
            databaseManager.executeTransaction {
                userTable.insert {
                    it[userTable.userUUID] = userUUID
                    it[userTable.skinId] = skinId
                    it[userTable.updatedAt] = System.currentTimeMillis()
                }
            }
            true
        } catch (e: Exception) {
            warn { "写入皮肤 profile 关联失败（create）: user=$userUUID, skin=$skinId, reason=${e.message}" }
            false
        }
    }

    /**
     * 仅更新已存在的 profile 绑定；目标行不存在时返回 `false`。
     */
    fun updateBinding(userUUID: UUID, skinId: UUID): Boolean {
        return try {
            val updated = databaseManager.executeTransaction {
                userTable.update({ userTable.userUUID eq userUUID }) {
                    it[userTable.skinId] = skinId
                    it[userTable.updatedAt] = System.currentTimeMillis()
                }
            }
            updated > 0
        } catch (e: Exception) {
            warn { "更新皮肤 profile 关联失败: user=$userUUID, skin=$skinId, reason=${e.message}" }
            false
        }
    }

    /**
     * 仅删除指定 user 的 profile 绑定；返回是否实际删除了行。
     */
    fun deleteBinding(userUUID: UUID): Boolean {
        return try {
            databaseManager.executeTransaction {
                userTable.deleteWhere { userTable.userUUID eq userUUID } > 0
            }
        } catch (e: Exception) {
            warn { "删除皮肤 profile 关联失败: user=$userUUID, reason=${e.message}" }
            false
        }
    }

    /**
     * 把 source user 的绑定移动到 target user（仅更新主键 `user_uuid`）；source 不存在时返回 `false`。
     */
    fun moveBinding(sourceUserUUID: UUID, targetUserUUID: UUID): Boolean {
        if (sourceUserUUID == targetUserUUID) {
            return true
        }
        return try {
            val updated = databaseManager.executeTransaction {
                userTable.update({ userTable.userUUID eq sourceUserUUID }) {
                    it[userTable.userUUID] = targetUserUUID
                    it[userTable.updatedAt] = System.currentTimeMillis()
                }
            }
            updated > 0
        } catch (e: Exception) {
            warn { "迁移皮肤 profile 关联失败: source=$sourceUserUUID, target=$targetUserUUID, reason=${e.message}" }
            false
        }
    }
}
