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

package icu.h2l.login.merge.service

import icu.h2l.api.db.table.UserTable
import icu.h2l.login.merge.api.db.MergeEntryTable
import icu.h2l.login.merge.api.db.MergeFloodgateAuthTable
import icu.h2l.login.merge.api.db.MergeOfflineAuthTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MergeTargetTablesTest {
    private val userTable = UserTable("hz_")

    @Test
    fun `local target table names match auth module tables`() {
        assertEquals("hz_offline_auth", MergeOfflineAuthTable("hz_", userTable).tableName)
        assertEquals("hz_floodgate_auth", MergeFloodgateAuthTable("hz_", userTable).tableName)
        assertEquals("hz_entry_mojang", MergeEntryTable("mojang", "hz_", userTable).tableName)
    }

    @Test
    fun `local target tables expose the columns written by migrators`() {
        val offline = MergeOfflineAuthTable("hz_", userTable)
        assertEquals(
            listOf("name", "password_hash", "hash_format", "user_uuid"),
            listOf(offline.name.name, offline.passwordHash.name, offline.hashFormat.name, offline.userUUID.name),
        )
        val floodgate = MergeFloodgateAuthTable("hz_", userTable)
        assertEquals(
            listOf("name", "xuid", "user_uuid", "game_uuid"),
            listOf(floodgate.name.name, floodgate.xuid.name, floodgate.userUUID.name, floodgate.gameUuid.name),
        )
        val entry = MergeEntryTable("mojang", "hz_", userTable)
        assertEquals(
            listOf("name", "uuid", "pid"),
            listOf(entry.name.name, entry.uuid.name, entry.pid.name),
        )
    }
}
