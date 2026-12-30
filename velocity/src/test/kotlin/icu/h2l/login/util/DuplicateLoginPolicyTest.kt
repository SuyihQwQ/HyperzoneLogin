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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DuplicateLoginPolicyTest {
    @Test
    fun `ctd kick existing works in offline mode and respects check-ip flag`() {
        val policy = DuplicateLoginPolicy.fromConfiguration(CtdConfig(kick = true, checkIp = false, onlineMode = false))
        assertTrue(policy.kickExisting)
        assertFalse(policy.checkIp)
        assertTrue(policy.canKickExisting("10.0.0.1", listOf("10.0.0.2")))

        val checked = DuplicateLoginPolicy.fromConfiguration(CtdConfig(kick = true, checkIp = true, onlineMode = true))
        assertTrue(checked.kickExisting)
        assertTrue(checked.checkIp)
        assertTrue(checked.canKickExisting("10.0.0.1", listOf("10.0.0.1")))
        assertFalse(checked.canKickExisting("10.0.0.1", listOf("10.0.0.2")))
        assertFalse(checked.canKickExisting(null, listOf("10.0.0.1")))
    }

    @Test
    fun `ctd kick disabled never kicks`() {
        val policy = DuplicateLoginPolicy.fromConfiguration(CtdConfig(kick = false, checkIp = false, onlineMode = true))
        assertFalse(policy.kickExisting)
        assertFalse(policy.canKickExisting("10.0.0.1", listOf("10.0.0.1")))
    }

    @Test
    fun `official velocity kick only applies in online mode`() {
        val online = DuplicateLoginPolicy.fromConfiguration(OfficialConfig(kick = true, onlineMode = true))
        assertTrue(online.kickExisting)
        assertFalse(online.checkIp)
        assertTrue(online.canKickExisting("10.0.0.1", listOf("10.0.0.2")))

        val offline = DuplicateLoginPolicy.fromConfiguration(OfficialConfig(kick = true, onlineMode = false))
        assertFalse(offline.kickExisting)

        val disabled = DuplicateLoginPolicy.fromConfiguration(OfficialConfig(kick = false, onlineMode = true))
        assertFalse(disabled.kickExisting)
    }

    @Test
    fun `unknown configuration safely disables kick`() {
        assertEquals(DuplicateLoginPolicy(false, false), DuplicateLoginPolicy.fromConfiguration(null))
        assertEquals(DuplicateLoginPolicy(false, false), DuplicateLoginPolicy.fromConfiguration(Any()))
    }

    private class CtdConfig(
        private val kick: Boolean,
        private val checkIp: Boolean,
        private val onlineMode: Boolean,
    ) {
        fun isKickExistingPlayers(): Boolean = kick
        fun isKickExistingPlayersCheckIp(): Boolean = checkIp
        fun isOnlineMode(): Boolean = onlineMode
    }

    private class OfficialConfig(
        private val kick: Boolean,
        private val onlineMode: Boolean,
    ) {
        fun isOnlineModeKickExistingPlayers(): Boolean = kick
        fun isOnlineMode(): Boolean = onlineMode
    }
}
