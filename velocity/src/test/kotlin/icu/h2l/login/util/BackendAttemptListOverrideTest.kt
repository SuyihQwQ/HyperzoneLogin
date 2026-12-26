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

package icu.h2l.login.util

import icu.h2l.api.db.User
import icu.h2l.api.player.BackendAttemptListOverrideRegistry
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackendAttemptListOverrideTest {
    @AfterEach
    fun tearDown() {
        BackendAttemptListOverrideRegistry.clearAll()
    }

    private fun player(
        authChannelId: String?,
        method: HyperZoneLoginMethod?,
        attachedUser: User? = null,
    ): HyperZonePlayer {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        every { player.authChannelId } returns authChannelId
        every { player.loginMethod } returns method
        every { player.attachedUser } returns attachedUser
        return player
    }

    @Test
    fun `provider rule for a login method overrides list and treats empty values as disabled`() {
        BackendAttemptListOverrideRegistry.registerProvider("yggdrasil:mojang") {
            BackendAttemptListOverrideRegistry.Rule(true, listOf(" lobby ", "survival", "lobby", ""))
        }
        val player = player("yggdrasil:mojang", null)

        assertEquals(listOf("lobby", "survival"), BackendAttemptListOverride.resolve(player))
        assertFalse(BackendAttemptListOverride.isExplicitlyDisabled(player))
        assertEquals(
            listOf("lobby", "survival"),
            BackendAttemptListOverrideRegistry.resolveServers(player),
        )
    }

    @Test
    fun `disabled rule uses Velocity native list and does not fall back to GN backend route`() {
        BackendAttemptListOverrideRegistry.registerProvider("floodgate-netease") {
            BackendAttemptListOverrideRegistry.Rule(false, listOf("lobby"))
        }
        val player = player("floodgate", HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_NETEASE))

        assertNull(BackendAttemptListOverride.resolve(player))
        assertTrue(BackendAttemptListOverride.isExplicitlyDisabled(player))
    }

    @Test
    fun `unconfigured login method has no override`() {
        val player = player("offline", HyperZoneLoginMethod(HyperZoneLoginMethodKind.OFFLINE))

        assertNull(BackendAttemptListOverride.resolve(player))
        assertFalse(BackendAttemptListOverride.isExplicitlyDisabled(player))
    }

    @Test
    fun `profile registration method takes priority over current login method for routing`() {
        BackendAttemptListOverrideRegistry.registerProvider("yggdrasil:mojang") {
            BackendAttemptListOverrideRegistry.Rule(true, listOf("official-lobby"))
        }
        BackendAttemptListOverrideRegistry.registerProvider("yggdrasil:littleskin") {
            BackendAttemptListOverrideRegistry.Rule(true, listOf("skin-lobby"))
        }
        val user = User(
            id = java.util.UUID.randomUUID(),
            registrationLoginMethod = HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL, "Mojang Official"),
            registrationLoginMethodKey = "yggdrasil:mojang",
        )
        val player = player(
            "yggdrasil:littleskin",
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE, "Little Skin"),
            attachedUser = user,
        )

        assertEquals(listOf("official-lobby"), BackendAttemptListOverride.resolve(player))
        assertTrue(BackendAttemptListOverrideRegistry.isBoundDifferentMethod(player))
    }

    @Test
    fun `disabled registration method does not use current method override`() {
        BackendAttemptListOverrideRegistry.registerProvider("yggdrasil:mojang") {
            BackendAttemptListOverrideRegistry.Rule(false, listOf("official-lobby"))
        }
        BackendAttemptListOverrideRegistry.registerProvider("yggdrasil:littleskin") {
            BackendAttemptListOverrideRegistry.Rule(true, listOf("skin-lobby"))
        }
        val user = User(
            id = java.util.UUID.randomUUID(),
            registrationLoginMethod = HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL, "Mojang Official"),
            registrationLoginMethodKey = "yggdrasil:mojang",
        )
        val player = player(
            "yggdrasil:littleskin",
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE, "Little Skin"),
            attachedUser = user,
        )

        assertNull(BackendAttemptListOverride.resolve(player))
        assertTrue(BackendAttemptListOverride.isExplicitlyDisabled(player))
    }

    @Test
    fun `floodgate international and netease use separate keys`() {
        BackendAttemptListOverrideRegistry.registerProvider("floodgate-international") {
            BackendAttemptListOverrideRegistry.Rule(true, listOf("lobby"))
        }
        val international = player("floodgate", HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL))
        val netease = player("floodgate", HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_NETEASE))

        assertEquals(listOf("lobby"), BackendAttemptListOverride.resolve(international))
        assertNull(BackendAttemptListOverride.resolve(netease))
    }
}
