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

package icu.h2l.login.merge.api.db

import icu.h2l.api.db.table.UserTable
import org.jetbrains.exposed.sql.Table

/**
 * data-merge 使用的目标模块表定义（本地副本）。
 *
 * data-merge 既可作为 monolith 内置模块运行，也可作为独立插件与各认证模块分别加载；
 * 由于 Velocity 插件类加载器相互隔离，独立部署时不能直接引用其他模块 jar 内的 Table 类。
 * 这里按表名/列定义镜像 `auth-offline` / `auth-floodgate` / `auth-yggd` 的私有表结构；
 * 修改这些模块的表结构时必须同步更新本文件。
 */
class MergeOfflineAuthTable(prefix: String, userTable: UserTable) : Table("${prefix}offline_auth") {
    val id = integer("id").autoIncrement()
    val name = varchar("name", 32)
    val passwordHash = varchar("password_hash", 255)
    val hashFormat = varchar("hash_format", 32)
    val userUUID = uuid("user_uuid").references(userTable.id)
    val email = varchar("email", 255).nullable()
    val recoveryCodeHash = varchar("recovery_code_hash", 255).nullable()
    val recoveryCodeExpireAt = long("recovery_code_expire_at").nullable()
    val recoveryRequestedAt = long("recovery_requested_at").nullable()
    val recoveryVerifyTries = integer("recovery_verify_tries").default(0)
    val resetPasswordVerifiedUntil = long("reset_password_verified_until").nullable()
    val loginFailCount = integer("login_fail_count").default(0)
    val loginBlockedUntil = long("login_blocked_until").nullable()
    val sessionIp = varchar("session_ip", 64).nullable()
    val sessionIssuedAt = long("session_issued_at").nullable()
    val sessionExpiresAt = long("session_expires_at").nullable()
    val totpSecret = varchar("totp_secret", 64).nullable()

    init {
        uniqueIndex("${tableName}_name", name)
        uniqueIndex("${tableName}_user_uuid", userUUID)
        uniqueIndex("${tableName}_email", email)
    }

    override val primaryKey = PrimaryKey(id)
}

class MergeFloodgateAuthTable(prefix: String, userTable: UserTable) : Table("${prefix}floodgate_auth") {
    val id = integer("id").autoIncrement()
    val name = varchar("name", 32)
    val xuid = long("xuid")
    val userUUID = uuid("user_uuid").references(userTable.id)
    val gameUuid = uuid("game_uuid").nullable()

    init {
        uniqueIndex("${tableName}_xuid", xuid)
        uniqueIndex("${tableName}_user_uuid", userUUID)
    }

    override val primaryKey = PrimaryKey(id)
}

class MergeEntryTable(entryId: String, prefix: String, userTable: UserTable) : Table("${prefix}entry_$entryId") {
    val id = integer("id").autoIncrement()
    val name = varchar("name", 32)
    val uuid = uuid("uuid")
    val pid = uuid("pid").references(userTable.id)

    init {
        uniqueIndex(name, uuid)
    }

    override val primaryKey = PrimaryKey(id)
}
