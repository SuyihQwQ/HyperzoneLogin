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

package icu.h2l.login.vServer.outpre

import icu.h2l.api.player.ProfileSkinReadinessRegistry
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OutPreSkinWaitTest {
    private val defaultTimeout = OutPreVServerAuth.FLOODGATE_SKIN_WAIT_MILLIS
    private val rawGrace = OutPreVServerAuth.NETEASE_SKIN_PACKET_GRACE_MILLIS
    private val rawProcessTimeout = OutPreVServerAuth.NETEASE_SKIN_PROCESS_TIMEOUT_MILLIS

    @Test
    fun `releases immediately once textures exist`() {
        assertFalse(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = 0,
                defaultTimeoutMillis = defaultTimeout,
                netease = true,
                rawState = ProfileSkinReadinessRegistry.State.RECEIVED,
                hasTextures = true,
            )
        )
    }

    @Test
    fun `floodgate waits until default timeout`() {
        assertTrue(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = defaultTimeout - 1,
                defaultTimeoutMillis = defaultTimeout,
                netease = false,
                rawState = null,
                hasTextures = false,
            )
        )
        assertFalse(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = defaultTimeout,
                defaultTimeoutMillis = defaultTimeout,
                netease = false,
                rawState = null,
                hasTextures = false,
            )
        )
    }

    @Test
    fun `netease without raw packet only waits short grace for persona or no-skin clients`() {
        assertTrue(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = rawGrace - 1,
                defaultTimeoutMillis = defaultTimeout,
                netease = true,
                rawState = null,
                hasTextures = false,
            )
        )
        assertFalse(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = rawGrace,
                defaultTimeoutMillis = defaultTimeout,
                netease = true,
                rawState = null,
                hasTextures = false,
            )
        )
    }

    @Test
    fun `netease waits for MineSkin after raw packet received`() {
        assertTrue(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = defaultTimeout + 1,
                defaultTimeoutMillis = defaultTimeout,
                netease = true,
                rawState = ProfileSkinReadinessRegistry.State.RECEIVED,
                hasTextures = false,
            )
        )
        assertTrue(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = rawProcessTimeout - 1,
                defaultTimeoutMillis = defaultTimeout,
                netease = true,
                rawState = ProfileSkinReadinessRegistry.State.RECEIVED,
                hasTextures = false,
            )
        )
        assertFalse(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = rawProcessTimeout,
                defaultTimeoutMillis = defaultTimeout,
                netease = true,
                rawState = ProfileSkinReadinessRegistry.State.RECEIVED,
                hasTextures = false,
            )
        )
    }

    @Test
    fun `netease failure releases immediately`() {
        assertFalse(
            OutPreVServerAuth.decideSkinWait(
                elapsedMillis = 10,
                defaultTimeoutMillis = defaultTimeout,
                netease = true,
                rawState = ProfileSkinReadinessRegistry.State.FAILED,
                hasTextures = false,
            )
        )
    }
}
