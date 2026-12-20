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

package icu.h2l.login.player

import com.velocitypowered.api.event.EventManager
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.util.GameProfile
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.config.CoreConfig
import io.mockk.every
import io.mockk.mockk
import net.kyori.adventure.text.logger.slf4j.ComponentLogger
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import util.MockStaticUtil
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture

class ProfilePropertiesApplySupportTest {
    @TempDir
    lateinit var dataDirectory: Path

    private lateinit var hyperPlayer: HyperZonePlayer
    private lateinit var proxyPlayer: Player
    private val identityUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")

    @BeforeEach
    fun setUp() {
        MockStaticUtil.setCoreConfig(CoreConfig())
        val proxy = mockk<ProxyServer>(relaxed = true)
        val eventManager = mockk<EventManager>()
        every { proxy.eventManager } returns eventManager
        every { eventManager.fire(any<Any>()) } answers {
            CompletableFuture.completedFuture(firstArg<Any>())
        }
        HyperZoneLoginMain(proxy, ComponentLogger.logger("ProfilePropertiesApplySupportTest"), dataDirectory, mockk<HyperZoneApi>(relaxed = true))

        hyperPlayer = mockk(relaxed = true)
        proxyPlayer = mockk(relaxed = true)
        every { hyperPlayer.logLabel } returns "TestPlayer"
        every { hyperPlayer.getProxyPlayerOrNull() } returns proxyPlayer
    }

    @AfterEach
    fun tearDown() {
        MockStaticUtil.clear()
    }

    @Test
    fun `keeps textures already present on proxy player profile`() {
        val textures = GameProfile.Property("textures", "value", "signature")
        every { hyperPlayer.getAttachedGameProfile() } returns GameProfile(identityUuid, "TestPlayer", emptyList())
        every { proxyPlayer.gameProfile } returns GameProfile(identityUuid, "TestPlayer", listOf(textures))

        val result = ProfilePropertiesApplySupport.applyAsync(hyperPlayer).join()

        assertNotNull(result)
        assertEquals(listOf(textures), result!!.properties)
    }

    @Test
    fun `merges proxy properties with base profile without duplicates`() {
        val textures = GameProfile.Property("textures", "value", "signature")
        val custom = GameProfile.Property("custom", "v", "s")
        val base = GameProfile(identityUuid, "TestPlayer", listOf(textures, custom))
        every { proxyPlayer.gameProfile } returns GameProfile(identityUuid, "TestPlayer", listOf(textures))

        val result = ProfilePropertiesApplySupport.applyAsync(hyperPlayer, base).join()

        assertNotNull(result)
        assertEquals(2, result!!.properties.size)
        assertTrue(result.properties.any { it.name == "textures" })
        assertTrue(result.properties.any { it.name == "custom" })
    }

    @Test
    fun `uses attached identity when proxy player has no properties`() {
        val identity = GameProfile(identityUuid, "TestPlayer", emptyList())
        every { hyperPlayer.getAttachedGameProfile() } returns identity
        every { proxyPlayer.gameProfile } returns identity

        val result = ProfilePropertiesApplySupport.applyAsync(hyperPlayer).join()

        assertNotNull(result)
        assertEquals(identity.id, result!!.id)
        assertEquals(identity.name, result.name)
        assertEquals(emptyList<GameProfile.Property>(), result.properties)
    }
}
