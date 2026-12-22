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

import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.db.InGameProfile
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.config.CoreConfig
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import util.MockStaticUtil
import java.util.UUID

class OutPreIdentityMismatchTest {
    private val oldUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val newUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private lateinit var outPre: OutPreVServerAuth

    @BeforeEach
    fun setUp() {
        MockStaticUtil.setCoreConfig(CoreConfig())
        outPre = OutPreVServerAuth(mockk<ProxyServer>(relaxed = true))
    }

    @AfterEach
    fun tearDown() {
        MockStaticUtil.clear()
    }

    @Test
    fun `detects mismatch only after login success has been sent`() {
        val active = InGameProfile(UUID.randomUUID(), UUID.randomUUID(), "Steve", newUuid)

        assertTrue(
            outPre.hasLoginSuccessIdentityMismatch(
                hyperPlayer(sent = true, successUuid = oldUuid, active = active)
            )
        )
        assertFalse(
            outPre.hasLoginSuccessIdentityMismatch(
                hyperPlayer(sent = false, successUuid = oldUuid, active = active)
            )
        )
        assertFalse(
            outPre.hasLoginSuccessIdentityMismatch(
                hyperPlayer(
                    sent = true,
                    successUuid = newUuid,
                    active = InGameProfile(UUID.randomUUID(), UUID.randomUUID(), "Steve", newUuid),
                )
            )
        )
    }

    @Test
    fun `reconnects for online players when struck blocking mode is enabled`() {
        val active = InGameProfile(UUID.randomUUID(), UUID.randomUUID(), "Steve", newUuid)
        val player = hyperPlayer(sent = true, successUuid = oldUuid, active = active, online = true)

        assertTrue(outPre.shouldReconnectForIdentityMismatch(player))
    }

    @Test
    fun `does not reconnect for online players when struck mode is disabled`() {
        val config = CoreConfig().let { core ->
            core.copy(vServer = core.vServer.copy(outpre = core.vServer.outpre.copy(struckOnlineMode = false)))
        }
        MockStaticUtil.setCoreConfig(config)
        val active = InGameProfile(UUID.randomUUID(), UUID.randomUUID(), "Steve", newUuid)
        val player = hyperPlayer(sent = true, successUuid = oldUuid, active = active, online = true)

        assertFalse(outPre.shouldReconnectForIdentityMismatch(player))
    }

    @Test
    fun `reconnects for offline bridge players so pre-resolution can apply`() {
        val active = InGameProfile(UUID.randomUUID(), UUID.randomUUID(), "Steve", newUuid)
        val player = hyperPlayer(sent = true, successUuid = oldUuid, active = active, online = false)

        assertTrue(outPre.shouldReconnectForIdentityMismatch(player))
    }

    private fun hyperPlayer(
        sent: Boolean,
        successUuid: UUID,
        active: InGameProfile?,
        online: Boolean = true,
        successName: String = "Steve",
    ): HyperZonePlayer {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        every { player.hasLoginSuccessBeenSent() } returns sent
        every { player.loginSuccessIdentity } returns ClientLoginIdentity(successName, successUuid)
        every { player.activeInGameProfile } returns active
        every { player.isOnlinePlayer } returns online
        return player
    }
}
