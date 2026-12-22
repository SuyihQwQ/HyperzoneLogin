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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class ProfileSkinReadinessRegistryTest {
    private val uuid = UUID.fromString("11111111-1111-1111-1111-111111111111")

    @AfterEach
    fun tearDown() {
        ProfileSkinReadinessRegistry.clearAll()
    }

    @Test
    fun `tracks received completed and failed transitions`() {
        assertNull(ProfileSkinReadinessRegistry.state(uuid))
        assertFalse(ProfileSkinReadinessRegistry.isReceived(uuid))
        assertFalse(ProfileSkinReadinessRegistry.isFinished(uuid))

        ProfileSkinReadinessRegistry.markReceived(uuid)
        assertTrue(ProfileSkinReadinessRegistry.isReceived(uuid))
        assertFalse(ProfileSkinReadinessRegistry.isFinished(uuid))

        ProfileSkinReadinessRegistry.markCompleted(uuid)
        assertEquals(ProfileSkinReadinessRegistry.State.COMPLETED, ProfileSkinReadinessRegistry.state(uuid))
        assertTrue(ProfileSkinReadinessRegistry.isFinished(uuid))

        ProfileSkinReadinessRegistry.markFailed(uuid)
        assertEquals(ProfileSkinReadinessRegistry.State.FAILED, ProfileSkinReadinessRegistry.state(uuid))
        assertTrue(ProfileSkinReadinessRegistry.isFinished(uuid))
    }

    @Test
    fun `clear removes only the target player`() {
        val other = UUID.fromString("22222222-2222-2222-2222-222222222222")
        ProfileSkinReadinessRegistry.markReceived(uuid)
        ProfileSkinReadinessRegistry.markCompleted(other)

        ProfileSkinReadinessRegistry.clear(uuid)

        assertNull(ProfileSkinReadinessRegistry.state(uuid))
        assertEquals(ProfileSkinReadinessRegistry.State.COMPLETED, ProfileSkinReadinessRegistry.state(other))
    }
}
