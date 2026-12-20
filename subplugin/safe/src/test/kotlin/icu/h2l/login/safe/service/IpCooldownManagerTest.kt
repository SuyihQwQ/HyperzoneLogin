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

package icu.h2l.login.safe.service

import icu.h2l.login.safe.config.CooldownSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IpCooldownManagerTest {
    @Test
    fun `triggers cooldown after configured violations and expires it`() {
        var now = 0L
        val manager = IpCooldownManager(
            settings = { CooldownSettings(enabled = true, triggerAttempts = 3, windowSeconds = 10, cooldownSeconds = 60) },
            clock = { now },
        )

        assertNull(manager.recordViolation("1.2.3.4"))
        assertNull(manager.recordViolation("1.2.3.4"))
        val triggered = manager.recordViolation("1.2.3.4")
        assertNotNull(triggered)
        assertTrue(triggered!!.blocked)
        assertEquals(60L, triggered.remainingSeconds)

        now = 30_000L
        val active = manager.getCooldownState("1.2.3.4")
        assertNotNull(active)
        assertEquals(30L, active!!.remainingSeconds)

        now = 61_000L
        assertNull(manager.getCooldownState("1.2.3.4"))
        assertFalse(manager.isTrackingIp("1.2.3.4"))
    }

    @Test
    fun `hot reloaded settings take effect immediately`() {
        var settings = CooldownSettings(enabled = true, triggerAttempts = 2, windowSeconds = 10, cooldownSeconds = 60)
        val manager = IpCooldownManager(settings = { settings }, clock = { 0L })

        assertNull(manager.recordViolation("1.2.3.4"))
        settings = settings.copy(enabled = false)
        assertNull(manager.recordViolation("1.2.3.4"))
        assertNull(manager.getCooldownState("1.2.3.4"))
    }

    @Test
    fun `tracked ips are swept and bounded`() {
        var now = 0L
        val manager = IpCooldownManager(
            settings = { CooldownSettings(enabled = true, triggerAttempts = 1, windowSeconds = 10, cooldownSeconds = 5) },
            clock = { now },
            maxTrackedIps = 8,
        )

        repeat(100) { index ->
            manager.recordViolation("ip-$index")
        }
        assertTrue(manager.trackedIpCount() <= 8, "tracked ips must stay bounded")

        now = 20_000L
        assertNull(manager.getCooldownState("ip-0"))
        assertFalse(manager.isTrackingIp("ip-0"))
    }
}
