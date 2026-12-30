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

package icu.h2l.login.database

import icu.h2l.login.database.migration.legacyDropIndexSql
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DatabasePostgresqlConfigTest {
    @Test
    fun `postgresql config builds standard jdbc url and driver`() {
        val config = DatabaseConfig.postgresql(
            host = "db.example.com",
            port = 5433,
            database = "hzl",
            username = "hzl",
            password = "secret",
            tablePrefix = "hz_",
            parameters = "sslmode=require",
        )

        assertEquals("jdbc:postgresql://db.example.com:5433/hzl?sslmode=require", config.jdbcUrl)
        assertEquals("org.postgresql.Driver", config.driverClassName)
        assertEquals("hz_", config.tablePrefix)
    }

    @Test
    fun `postgresql config omits empty query string`() {
        val config = DatabaseConfig.postgresql(
            host = "localhost",
            database = "hzl",
            username = "postgres",
            password = "",
            parameters = " ",
        )

        assertEquals("jdbc:postgresql://localhost:5432/hzl", config.jdbcUrl)
    }

    @Test
    fun `legacy index drop uses postgres syntax and mysql syntax respectively`() {
        val quote: (String) -> String = { "\"$it\"" }
        assertEquals(
            "DROP INDEX IF EXISTS \"hz_profile_name\"",
            legacyDropIndexSql("PostgreSQL", "hz_profile", "hz_profile_name", quote),
        )
        assertEquals(
            "ALTER TABLE \"hz_profile\" DROP INDEX \"hz_profile_name\"",
            legacyDropIndexSql("MySQL", "hz_profile", "hz_profile_name", quote),
        )
    }
}
