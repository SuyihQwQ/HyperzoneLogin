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

package icu.h2l.api.player

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID

class LoginSuccessIdentityHintRegistryTest {
    private val loginUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val target = ClientLoginIdentity("TargetName", UUID.fromString("22222222-2222-2222-2222-222222222222"))

    @AfterEach
    fun tearDown() {
        LoginSuccessIdentityHintRegistry.clearAll()
    }

    @Test
    fun `remembers and peeks identity by login uuid`() {
        LoginSuccessIdentityHintRegistry.remember(loginUuid, target)

        assertEquals(target, LoginSuccessIdentityHintRegistry.peek(loginUuid))
    }

    @Test
    fun `clear removes hint`() {
        LoginSuccessIdentityHintRegistry.remember(loginUuid, target)
        LoginSuccessIdentityHintRegistry.clear(loginUuid)

        assertNull(LoginSuccessIdentityHintRegistry.peek(loginUuid))
    }

    @Test
    fun `expired hint is ignored`() {
        LoginSuccessIdentityHintRegistry.remember(loginUuid, target, ttlMillis = 1)
        Thread.sleep(10)

        assertNull(LoginSuccessIdentityHintRegistry.peek(loginUuid))
    }
}
