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

import icu.h2l.api.event.auth.AuthenticationFailureEvent
import icu.h2l.login.safe.RecordingMessageService
import icu.h2l.login.safe.config.SafeConfig
import icu.h2l.login.safe.config.SafeConfigSnapshot
import icu.h2l.login.safe.config.SafeSettingsProvider
import io.netty.channel.embedded.EmbeddedChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.logging.Logger

class EntryGuardTest {
    private lateinit var messages: RecordingMessageService
    private lateinit var snapshot: SafeConfigSnapshot

    @BeforeEach
    fun setUp() {
        messages = RecordingMessageService()
        messages.bind()
        snapshot = SafeConfigSnapshot.fromDefaults(SafeConfig())
    }

    private fun guard(
        snapshotProvider: () -> SafeConfigSnapshot = { snapshot },
        now: () -> Long = { 0L },
    ): Triple<EntryGuard, IpConcurrentOnlineGuard, ConnectionRateLimiter> {
        val settings = SafeSettingsProvider { snapshotProvider() }
        val global = ConnectionRateLimiter(settings = { settings.current().globalRateLimit }, clock = now)
        val ip = ConnectionRateLimiter(settings = { settings.current().ipRateLimit }, clock = now)
        val strictGlobal = ConnectionRateLimiter(settings = { settings.current().strictGlobalRateLimit }, clock = now)
        val strictIp = ConnectionRateLimiter(settings = { settings.current().strictIpRateLimit }, clock = now)
        val ipCooldown = IpCooldownManager(settings = { settings.current().ipCooldown }, clock = now)
        val authCooldown = IpCooldownManager(settings = { settings.current().authFailure }, clock = now)
        val strict = StrictModeController(settings = { settings.current().strictMode }, clock = now, logger = Logger.getLogger("test"))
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
        return Triple(entryGuard, concurrent, ip)
    }

    @Test
    fun `username validation rejects before touching rate limiters`() {
        val (entryGuard, _, ipLimiter) = guard()

        val decision = entryGuard.evaluatePreLogin("bad name!", "1.2.3.4", "ch-1")

        assertTrue(decision is EntryGuard.GuardDecision.Denied)
        assertEquals("safe.entry-rejected", messages.lastKey())
        assertTrue(messages.calls.any { it.key == "safe.username.pattern-invalid" })
        assertFalse(ipLimiter.isTracking("1.2.3.4"))
    }

    @Test
    fun `bypass guard applies the same rate limits without username validation`() {
        val (entryGuard, _, _) = guard()

        val allowed = entryGuard.evaluateBypass("1.2.3.4", "ch-1")
        assertTrue(allowed is EntryGuard.GuardDecision.Allowed)

        repeat(8) { index ->
            entryGuard.evaluateBypass("1.2.3.4", "ch-${index + 2}")
        }
        // 第 9 次尝试触发第 1 次限流；累计 3 次后进入 IP 冷却。
        entryGuard.evaluateBypass("1.2.3.4", "ch-over-1")
        val denied = entryGuard.evaluateBypass("1.2.3.4", "ch-over-2")
        assertTrue(denied is EntryGuard.GuardDecision.Denied)
        assertEquals("safe.ip-rate-limited.cooldown", messages.lastKey())
    }

    @Test
    fun `concurrent limit rejects a new channel and releases on demand`() {
        snapshot = SafeConfigSnapshot.fromDefaults(SafeConfig())
        val (entryGuard, concurrent, _) = guard(snapshotProvider = {
            snapshot.copy(ipLimit = icu.h2l.login.safe.config.ConcurrentLimitSettings(enabled = true, max = 1))
        })

        assertTrue(entryGuard.evaluateBypass("1.2.3.4", "ch-1") is EntryGuard.GuardDecision.Allowed)
        assertTrue(entryGuard.evaluateBypass("1.2.3.4", "ch-2") is EntryGuard.GuardDecision.Denied)
        assertEquals("safe.ip-concurrent-limit", messages.lastKey())

        concurrent.release("ch-1")
        assertTrue(entryGuard.evaluateBypass("1.2.3.4", "ch-3") is EntryGuard.GuardDecision.Allowed)
    }

    @Test
    fun `concurrent slot is released when channel closes`() {
        val (entryGuard, concurrent, _) = guard(snapshotProvider = {
            SafeConfigSnapshot.fromDefaults(SafeConfig()).copy(
                ipLimit = icu.h2l.login.safe.config.ConcurrentLimitSettings(enabled = true, max = 1),
            )
        })
        val first = EmbeddedChannel()

        assertTrue(entryGuard.evaluateBypass("1.2.3.4", "ch-1", channel = first) is EntryGuard.GuardDecision.Allowed)
        assertTrue(entryGuard.evaluateBypass("1.2.3.4", "ch-2") is EntryGuard.GuardDecision.Denied)
        assertEquals(1, concurrent.currentCount("1.2.3.4"))

        first.close()
        assertEquals(0, concurrent.currentCount("1.2.3.4"))
        assertTrue(entryGuard.evaluateBypass("1.2.3.4", "ch-3") is EntryGuard.GuardDecision.Allowed)
    }

    @Test
    fun `ipv6 text forms share one concurrent quota`() {
        val (entryGuard, _, _) = guard(snapshotProvider = {
            SafeConfigSnapshot.fromDefaults(SafeConfig()).copy(
                ipLimit = icu.h2l.login.safe.config.ConcurrentLimitSettings(enabled = true, max = 1),
            )
        })

        assertTrue(entryGuard.evaluateBypass("0:0:0:0:0:0:0:1", "ch-1") is EntryGuard.GuardDecision.Allowed)
        assertTrue(entryGuard.evaluateBypass("::1", "ch-2") is EntryGuard.GuardDecision.Denied)
    }

    @Test
    fun `auth failure policy only counts credential failures`() {
        val policy = AuthFailureReasonPolicy()

        assertTrue(policy.shouldCount(AuthenticationFailureEvent.Reason.INVALID_CREDENTIALS))
        assertTrue(policy.shouldCount(AuthenticationFailureEvent.Reason.TOTP_INVALID))
        assertFalse(policy.shouldCount(AuthenticationFailureEvent.Reason.RATE_LIMITED))
        assertFalse(policy.shouldCount(AuthenticationFailureEvent.Reason.TIMEOUT))
        assertFalse(policy.shouldCount(AuthenticationFailureEvent.Reason.TOTP_REQUIRED))
    }
}
