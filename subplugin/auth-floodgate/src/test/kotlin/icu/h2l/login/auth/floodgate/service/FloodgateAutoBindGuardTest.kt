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

package icu.h2l.login.auth.floodgate.service

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FloodgateAutoBindGuardTest {
    @AfterEach
    fun tearDown() {
        FloodgateAutoBindGuard.clearAll()
    }

    @Test
    fun `suppress and clear are scoped by xuid`() {
        FloodgateAutoBindGuard.suppress(111L)

        assertTrue(FloodgateAutoBindGuard.isSuppressed(111L))
        assertFalse(FloodgateAutoBindGuard.isSuppressed(222L))

        FloodgateAutoBindGuard.clear(111L)
        assertFalse(FloodgateAutoBindGuard.isSuppressed(111L))
    }

    @Test
    fun `expired suppression is ignored`() {
        FloodgateAutoBindGuard.suppress(333L, ttlMillis = 1)
        Thread.sleep(10)

        assertFalse(FloodgateAutoBindGuard.isSuppressed(333L))
    }
}
