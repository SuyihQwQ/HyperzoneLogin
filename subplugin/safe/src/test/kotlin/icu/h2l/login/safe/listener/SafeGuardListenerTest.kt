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

package icu.h2l.login.safe.listener

import com.velocitypowered.api.event.connection.LoginEvent
import com.velocitypowered.api.proxy.Player
import icu.h2l.api.event.connection.OpenPreLoginEvent
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.login.safe.RecordingMessageService
import icu.h2l.login.safe.config.ConcurrentLimitSettings
import icu.h2l.login.safe.config.SafeConfig
import icu.h2l.login.safe.config.SafeConfigSnapshot
import icu.h2l.login.safe.config.SafeSettingsProvider
import icu.h2l.login.safe.service.ConnectionRateLimiter
import icu.h2l.login.safe.service.EntryGuard
import icu.h2l.login.safe.service.GuardedChannels
import icu.h2l.login.safe.service.IpCooldownManager
import icu.h2l.login.safe.service.IpConcurrentOnlineGuard
import icu.h2l.login.safe.service.StrictModeController
import icu.h2l.login.safe.service.UsernameValidator
import io.mockk.every
import io.mockk.mockk
import io.netty.channel.embedded.EmbeddedChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.logging.Logger

class SafeGuardListenerTest {
    private lateinit var messages: RecordingMessageService
    private lateinit var snapshot: SafeConfigSnapshot

    @BeforeEach
    fun setUp() {
        messages = RecordingMessageService()
        messages.bind()
        snapshot = SafeConfigSnapshot.fromDefaults(SafeConfig()).copy(
            ipLimit = ConcurrentLimitSettings(enabled = true, max = 1),
        )
    }

    private fun createGuard(): Pair<EntryGuard, IpConcurrentOnlineGuard> {
        val settings = SafeSettingsProvider { snapshot }
        val global = ConnectionRateLimiter(settings = { settings.current().globalRateLimit })
        val ip = ConnectionRateLimiter(settings = { settings.current().ipRateLimit })
        val strictGlobal = ConnectionRateLimiter(settings = { settings.current().strictGlobalRateLimit })
        val strictIp = ConnectionRateLimiter(settings = { settings.current().strictIpRateLimit })
        val ipCooldown = IpCooldownManager(settings = { settings.current().ipCooldown })
        val authCooldown = IpCooldownManager(settings = { settings.current().authFailure })
        val strict = StrictModeController(
            settings = { settings.current().strictMode },
            logger = Logger.getLogger("safe-listener-test"),
        )
        val username = UsernameValidator(settings = { settings.current().username })
        val concurrent = IpConcurrentOnlineGuard(settings = { settings.current().ipLimit })
        val entryGuard = EntryGuard(
            settings = settings,
            globalRateLimiter = global,
            ipRateLimiter = ip,
            strictGlobalRateLimiter = strictGlobal,
            strictIpRateLimiter = strictIp,
            ipCooldownManager = ipCooldown,
            authFailureCooldownManager = authCooldown,
            strictModeController = strict,
            usernameValidator = username,
            ipConcurrentGuard = concurrent,
        )
        return entryGuard to concurrent
    }

    @Test
    fun `prelogin guard releases slot when channel closes`() {
        val (entryGuard, concurrent) = createGuard()
        val guardedChannels = GuardedChannels()
        val listener = PreLoginGuardListener(entryGuard, guardedChannels, concurrent)
        val channel = EmbeddedChannel()
        val event = OpenPreLoginEvent(
            uuid = UUID.randomUUID(),
            userName = "Player",
            host = "localhost",
            playerIp = "1.2.3.4",
            channel = channel,
        )

        listener.onOpenPreLogin(event)

        assertTrue(event.allow)
        assertEquals(1, concurrent.currentCount("1.2.3.4"))
        assertTrue(guardedChannels.isGuarded(channel.id().asLongText()))

        channel.close()

        assertEquals(0, concurrent.currentCount("1.2.3.4"))
        assertFalse(guardedChannels.isGuarded(channel.id().asLongText()))
    }

    @Test
    fun `bypass guard releases slot when channel closes without relying on DisconnectEvent`() {
        val (entryGuard, concurrent) = createGuard()
        val guardedChannels = GuardedChannels()
        val playerAccessor = mockk<HyperZonePlayerAccessor>(relaxed = true)
        val player = mockk<Player>(relaxed = true)
        every { player.uniqueId } returns UUID.randomUUID()
        every { player.username } returns "OnlinePlayer"
        every { player.isOnlineMode } returns true
        every { playerAccessor.getByPlayerOrNull(player) } returns null
        val channel = EmbeddedChannel()
        val listener = BypassGuardListener(
            playerAccessor = playerAccessor,
            guardedChannels = guardedChannels,
            entryGuard = entryGuard,
            settings = SafeSettingsProvider { snapshot },
            ipConcurrentGuard = concurrent,
            channelIdProvider = { "bypass-ch" },
            ipProvider = { "1.2.3.4" },
            channelProvider = { channel },
        )
        val loginEvent = LoginEvent(player, "server-id")

        listener.onLogin(loginEvent)

        assertTrue(loginEvent.result.isAllowed)
        assertEquals(1, concurrent.currentCount("1.2.3.4"))
        assertTrue(guardedChannels.isGuarded("bypass-ch"))

        channel.close()

        assertEquals(0, concurrent.currentCount("1.2.3.4"))
        assertFalse(guardedChannels.isGuarded("bypass-ch"))
    }
}
