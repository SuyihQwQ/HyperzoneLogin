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

package icu.h2l.login.auth.offline.listener

import icu.h2l.api.event.connection.OpenPreLoginEvent
import icu.h2l.login.auth.offline.config.AuthOfflineConfigLoader
import icu.h2l.login.auth.offline.type.OfflineUUIDType
import icu.h2l.login.auth.offline.util.ExtraUuidUtils
import icu.h2l.login.auth.offline.util.uuid.PCL2UUIDUtil
import io.mockk.mockk
import io.netty.channel.Channel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class OfflinePreLoginDetectionTest {
    @TempDir
    lateinit var tempDir: Path

    @BeforeEach
    fun setUp() {
        AuthOfflineConfigLoader.load(tempDir)
    }

    @Test
    fun `legacy client without UUID is treated as online by default`() {
        assertEquals(OfflineUUIDType.UNKNOWN, ExtraUuidUtils.matchType(null, "Steve"))

        val event = OpenPreLoginEvent(null, "Steve", "play.example.com", "1.2.3.4", mockk<Channel>(relaxed = true))
        OfflinePreLoginListener().onPreLogin(event)

        assertTrue(event.isOnline)
    }

    @Test
    fun `legacy client without UUID can still use offline host prefix`() {
        val event = OpenPreLoginEvent(null, "Steve", "offline.example.com", "1.2.3.4", mockk<Channel>(relaxed = true))
        OfflinePreLoginListener().onPreLogin(event)

        assertFalse(event.isOnline)
    }

    @Test
    fun `legacy client without UUID can be treated as offline by config`() {
        Files.writeString(
            tempDir.resolve("auth-offline.toml"),
            """
            [match.uuid-match]
            no-uuid = "offline"
            """.trimIndent() + "\n",
        )
        AuthOfflineConfigLoader.load(tempDir)

        assertEquals(OfflineUUIDType.NO_UUID, ExtraUuidUtils.matchType(null, "Steve"))
        val event = OpenPreLoginEvent(null, "Steve", "play.example.com", "1.2.3.4", mockk<Channel>(relaxed = true))
        OfflinePreLoginListener().onPreLogin(event)
        assertFalse(event.isOnline)
    }

    @Test
    fun `explicit offline zero and PCL2 UUIDs are still detected`() {
        assertEquals(
            OfflineUUIDType.ZERO,
            ExtraUuidUtils.matchType(UUID(0L, 0L), "Steve"),
        )
        assertEquals(
            OfflineUUIDType.OFFLINE,
            ExtraUuidUtils.matchType(ExtraUuidUtils.getNormalOfflineUUID("Steve"), "Steve"),
        )
        val pcl2 = PCL2UUIDUtil.getUUID("Steve")
        assertEquals(OfflineUUIDType.PCL, ExtraUuidUtils.matchType(pcl2, "Steve"))
    }
}
