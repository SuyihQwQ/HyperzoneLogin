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

import icu.h2l.login.safe.config.RateLimitSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConnectionRateLimiterTest {
    @Test
    fun `allows attempts up to the window limit and rejects the rest`() {
        var now = 0L
        val limiter = ConnectionRateLimiter(settings = { RateLimitSettings(2, 10) }, clock = { now })

        assertTrue(limiter.tryAcquire("ip"))
        assertTrue(limiter.tryAcquire("ip"))
        assertFalse(limiter.tryAcquire("ip"))

        now = 10_000L
        assertTrue(limiter.tryAcquire("ip"), "window must slide forward")
    }

    @Test
    fun `hot reloaded settings take effect immediately`() {
        var settings = RateLimitSettings(1, 10)
        val limiter = ConnectionRateLimiter(settings = { settings }, clock = { 0L })

        assertTrue(limiter.tryAcquire("ip"))
        assertFalse(limiter.tryAcquire("ip"))

        settings = RateLimitSettings(2, 10)
        assertTrue(limiter.tryAcquire("ip"))
    }

    @Test
    fun `stale keys are swept and tracked key count stays bounded`() {
        var now = 0L
        val limiter = ConnectionRateLimiter(
            settings = { RateLimitSettings(1, 10) },
            clock = { now },
            maxTrackedKeys = 8,
        )

        repeat(100) { index ->
            assertTrue(limiter.tryAcquire("ip-$index"))
        }
        assertTrue(limiter.trackedKeyCount() <= 8, "tracked keys must stay bounded")

        now = 20_000L
        assertTrue(limiter.tryAcquire("fresh"))
        assertTrue(limiter.trackedKeyCount() <= 8)
        assertFalse(limiter.isTracking("ip-0"))
    }

    @Test
    fun `protected keys are not evicted under capacity pressure`() {
        val limiter = ConnectionRateLimiter(
            settings = { RateLimitSettings(1, 10) },
            clock = { 0L },
            maxTrackedKeys = 3,
            protectedKeys = setOf(ConnectionRateLimiter.GLOBAL_KEY),
        )

        assertTrue(limiter.tryAcquire(ConnectionRateLimiter.GLOBAL_KEY))
        repeat(10) { index ->
            assertTrue(limiter.tryAcquire("ip-$index"))
        }

        assertTrue(limiter.isTracking(ConnectionRateLimiter.GLOBAL_KEY))
        assertEquals(true, limiter.trackedKeyCount() <= 3)
    }
}
