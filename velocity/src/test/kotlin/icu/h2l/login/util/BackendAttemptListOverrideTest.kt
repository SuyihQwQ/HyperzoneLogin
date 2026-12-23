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

import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.login.config.VServerConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BackendAttemptListOverrideTest {
    private fun config(enabled: Boolean = true) = VServerConfig.BackendAttemptListOverrideConfig(
        enabled = enabled,
        yggdrasilOfficial = listOf("official-a", " official-b ", "official-a"),
        yggdrasilSkinSite = listOf("skin-site"),
        floodgateInternational = listOf("floodgate-int"),
        floodgateNetease = listOf("floodgate-net"),
        offline = listOf("offline"),
    )

    @Test
    fun `disabled config always falls back to native velocity list`() {
        for (kind in HyperZoneLoginMethodKind.entries) {
            assertNull(BackendAttemptListOverride.listFor(kind, config(enabled = false)))
        }
    }

    @Test
    fun `enabled config maps each login method and cleans the list`() {
        assertEquals(
            listOf("official-a", "official-b"),
            BackendAttemptListOverride.listFor(HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL, config()),
        )
        assertEquals(
            listOf("skin-site"),
            BackendAttemptListOverride.listFor(HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE, config()),
        )
        assertEquals(
            listOf("floodgate-int"),
            BackendAttemptListOverride.listFor(HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL, config()),
        )
        assertEquals(
            listOf("floodgate-net"),
            BackendAttemptListOverride.listFor(HyperZoneLoginMethodKind.FLOODGATE_NETEASE, config()),
        )
        assertEquals(
            listOf("offline"),
            BackendAttemptListOverride.listFor(HyperZoneLoginMethodKind.OFFLINE, config()),
        )
    }

    @Test
    fun `empty list or null login method returns null so original velocity selection is used`() {
        val empty = VServerConfig.BackendAttemptListOverrideConfig(enabled = true)
        assertNull(BackendAttemptListOverride.listFor(HyperZoneLoginMethodKind.OFFLINE, empty))
        assertNull(BackendAttemptListOverride.listFor(null, config()))
    }
}
