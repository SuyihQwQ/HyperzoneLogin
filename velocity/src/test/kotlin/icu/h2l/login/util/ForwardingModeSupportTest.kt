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

import com.velocitypowered.api.util.GameProfile
import icu.h2l.login.inject.network.netty.replacer.adjustLegacyForgeClientToken
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith
import java.util.UUID

class ForwardingModeSupportTest {
    @Test
    fun `forwarding mode names parse across official and ctd spellings`() {
        assertEquals(ForwardingMode.MODERN, parseForwardingModeName("MODERN"))
        assertEquals(ForwardingMode.LEGACY, parseForwardingModeName("legacy"))
        assertEquals(ForwardingMode.BUNGEEGUARD, parseForwardingModeName("bungee-guard"))
        assertEquals(ForwardingMode.BUNGEEGUARD, parseForwardingModeName("BUNGEE_GUARD"))
        assertEquals(null, parseForwardingModeName(null))
        assertEquals(null, parseForwardingModeName("none"))
        assertEquals(null, parseForwardingModeName("NONE"))
        assertTrue(isModernForwarding(ForwardingMode.MODERN))
        assertTrue(isLegacyForwarding(ForwardingMode.LEGACY))
        assertTrue(isLegacyForwarding(ForwardingMode.BUNGEEGUARD))
        assertFalse(isLegacyForwarding(ForwardingMode.MODERN))
    }

    @Test
    fun `none forwarding mode is rejected`() {
        assertFailsWith<IllegalStateException> {
            requireSupportedForwardingMode("none", "player-info-forwarding-mode")
        }
        assertFailsWith<IllegalStateException> {
            requireSupportedForwardingMode(null, "player-info-forwarding-mode")
        }
    }

    @Test
    fun `legacy forwarding address contains host ip and undashed uuid`() {
        val profile = GameProfile(UUID.fromString("11111111-2222-3333-4444-555555555555"), "Steve", emptyList())
        val address = buildForwardingHandshakeAddress(
            ForwardingMode.LEGACY,
            "play.example.com",
            "1.2.3.4",
            profile,
            "secret".toByteArray(),
        )
        val parts = address.split('\u0000')
        assertEquals("play.example.com", parts[0])
        assertEquals("1.2.3.4", parts[1])
        assertEquals("11111111222233334444555555555555", parts[2])
    }

    @Test
    fun `legacy forwarding address includes skin texture properties`() {
        val textures = GameProfile.Property("textures", "texture-value", "signature")
        val profile = GameProfile(UUID.fromString("11111111-2222-3333-4444-555555555555"), "Steve", listOf(textures))
        val address = buildForwardingHandshakeAddress(
            ForwardingMode.LEGACY,
            "play.example.com",
            "1.2.3.4",
            profile,
            "secret".toByteArray(),
        )
        assertTrue(address.contains("textures"))
        assertTrue(address.contains("texture-value"))
        assertTrue(address.contains("signature"))
    }

    @Test
    fun `legacy forge token is added for legacy mode and removed for non-legacy mode`() {
        val profile = GameProfile(UUID.fromString("11111111-2222-3333-4444-555555555555"), "Steve", emptyList())
        val withToken = adjustLegacyForgeClientToken(profile, true)
        assertTrue(withToken.properties.any { it.name == "forgeClient" && it.value == "true" })
        val withoutToken = adjustLegacyForgeClientToken(withToken, false)
        assertFalse(withoutToken.properties.any { it.name == "forgeClient" })
        assertTrue(withoutToken.properties.isEmpty())
    }

    @Test
    fun `bungee guard address adds token property and modern leaves host unchanged`() {
        val profile = GameProfile(UUID.fromString("11111111-2222-3333-4444-555555555555"), "Steve", emptyList())
        val address = buildForwardingHandshakeAddress(
            ForwardingMode.BUNGEEGUARD,
            "play.example.com",
            "1.2.3.4",
            profile,
            "secret".toByteArray(),
        )
        assertTrue(address.contains("bungeeguard-token"))
        assertTrue(address.contains("secret"))

        assertEquals(
            "play.example.com",
            buildForwardingHandshakeAddress(
                ForwardingMode.MODERN,
                "play.example.com",
                "1.2.3.4",
                profile,
                "secret".toByteArray(),
            ),
        )
    }
}
