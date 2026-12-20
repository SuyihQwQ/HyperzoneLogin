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

import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.login.merge.config.MergeAmConfig
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Paths
import java.util.UUID

class AmDataMigratorTest {
    private val migrator = AmDataMigrator(
        dataDirectory = Paths.get("build", "tmp", "am-migrator-test"),
        databaseManager = mockk<HyperZoneDatabaseManager>(relaxed = true),
        config = MergeAmConfig(),
    )

    @Test
    fun `offline player uuid lowercases username to match auth-offline`() {
        val expected = UUID.nameUUIDFromBytes("OfflinePlayer:mixedcase".toByteArray(StandardCharsets.UTF_8))

        assertEquals(expected, migrator.generateOfflinePlayerUuid("MixedCase"))
        assertEquals(expected, migrator.generateOfflinePlayerUuid("mixedcase"))
    }
}
