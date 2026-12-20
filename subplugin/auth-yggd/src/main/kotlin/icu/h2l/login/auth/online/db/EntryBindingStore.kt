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

package icu.h2l.login.auth.online.db

import java.util.*

/**
 * Yggdrasil Entry 绑定存储抽象。
 *
 * 隔离凭证/服务层与具体数据库实现，便于单测与替换；
 * 每个方法只承担单一查询或单次写入职责，不包含隐式 upsert。
 */
interface EntryBindingStore {
    /** 按入口 + 渠道 UUID 读取全部绑定行（只读）。 */
    fun findEntriesByUuid(entryId: String, uuid: UUID): List<EntryRecord>

    /** 按入口 + 渠道 UUID 查询绑定的 HZL User UUID（只读）。 */
    fun findEntryByUuid(entryId: String, uuid: UUID): UUID?

    /** 插入一条新的入口绑定记录（只插入，不更新）。 */
    fun createEntry(entryId: String, name: String, uuid: UUID, pid: UUID): Boolean

    /** 删除指定入口、UUID 与 User 完全匹配的单条绑定。 */
    fun deleteEntry(entryId: String, uuid: UUID, pid: UUID): Boolean

    /** 显式更新指定入口 + UUID 的渠道名称。 */
    fun updateEntryName(entryId: String, uuid: UUID, newName: String): Boolean

    /** 按入口 + HZL User 读取全部绑定行（只读）。 */
    fun findEntriesByProfileId(entryId: String, userUUID: UUID): List<EntryRecord>

    /** 在多个入口中按渠道 UUID 查询绑定到的全部 HZL User UUID（只读）。 */
    fun findProfileIdsByUuid(entryIds: Collection<String>, uuid: UUID): Set<UUID>
}
