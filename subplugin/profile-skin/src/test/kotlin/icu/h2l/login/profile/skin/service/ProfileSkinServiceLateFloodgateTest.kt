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

package icu.h2l.login.profile.skin.service

import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.util.GameProfile
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.message.HyperZoneMessageService
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.profile.skin.config.ProfileSkinConfig
import icu.h2l.login.profile.skin.data.ProfileSkinTextures
import icu.h2l.login.profile.skin.db.ProfileSkinCacheRepository
import icu.h2l.login.profile.skin.event.ProfileSkinPreprocessEvent
import icu.h2l.login.profile.skin.net.ProfileSkinRestorer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Optional
import java.util.UUID

class ProfileSkinServiceLateFloodgateTest {
    @BeforeEach
    fun setUp() {
        HyperZoneMessageServiceProvider.bind(object : HyperZoneMessageService {
            override fun reload() = Unit

            override fun render(key: String, vararg placeholders: HyperZoneMessagePlaceholder): Component =
                Component.empty()

            override fun render(
                source: CommandSource?,
                key: String,
                vararg placeholders: HyperZoneMessagePlaceholder,
            ): Component = Component.empty()

            override fun render(
                player: HyperZonePlayer,
                key: String,
                vararg placeholders: HyperZoneMessagePlaceholder,
            ): Component = Component.empty()
        })
    }

    @Test
    fun `late floodgate skin caches textures and broadcasts without chat prompts`() {
        val value = Base64.getEncoder().encodeToString(
            """{"textures":{"SKIN":{"url":"https://example.com/skin.png"}}}""".toByteArray(StandardCharsets.UTF_8)
        )
        val signature = "signature"
        val textures = ProfileSkinTextures(value, signature)
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.hasAttachedUser() } returns true
        every { hyperPlayer.logLabel } returns "BedrockPlayer"
        val proxyPlayer = mockk<Player>(relaxed = true)
        every { proxyPlayer.isActive } returns true
        every { proxyPlayer.currentServer } returns Optional.empty()
        every { hyperPlayer.getProxyPlayerOrNull() } returns proxyPlayer

        val cacheRepository = mockk<ProfileSkinCacheRepository>(relaxed = true)
        every { cacheRepository.findLatestBySourceHash(any()) } returns null
        every { cacheRepository.create(any()) } answers { firstArg() }
        val bindingService = mockk<ProfileSkinBindingService>(relaxed = true)
        val runtimeCache = mockk<ProfileSkinRuntimeCache>(relaxed = true)
        val restorer = mockk<ProfileSkinRestorer>(relaxed = true)
        val userService = mockk<HyperZoneUserService>(relaxed = true)
        val playerAccessor = mockk<HyperZonePlayerAccessor>(relaxed = true)
        val broadcaster = mockk<ProfileSkinUpdateBroadcaster>(relaxed = true)
        every { broadcaster.broadcastSkinUpdate(hyperPlayer) } returns true
        every { broadcaster.isDeliveryComplete(hyperPlayer) } returns true

        val service = ProfileSkinService(
            config = ProfileSkinConfig(),
            cacheRepository = cacheRepository,
            bindingService = bindingService,
            runtimeCache = runtimeCache,
            restorer = restorer,
            userService = userService,
            playerAccessor = playerAccessor,
            updateBroadcaster = broadcaster,
        )
        val profile = GameProfile(
            UUID.fromString("11111111-1111-1111-1111-111111111111"),
            "BedrockPlayer",
            listOf(GameProfile.Property("textures", value, signature)),
        )

        service.onPreprocess(
            ProfileSkinPreprocessEvent(
                hyperZonePlayer = hyperPlayer,
                authenticatedProfile = profile,
                entryId = "floodgate",
                serverUrl = "floodgate",
            )
        )

        verify(exactly = 1) { runtimeCache.markResolved(hyperPlayer, textures) }
        verify(exactly = 1) { broadcaster.broadcastSkinUpdate(hyperPlayer) }
        verify(exactly = 0) { hyperPlayer.sendMessage(any()) }
    }

    @Test
    fun `initial floodgate login keeps processing prompts`() {
        val value = Base64.getEncoder().encodeToString(
            """{"textures":{"SKIN":{"url":"https://example.com/skin.png"}}}""".toByteArray(StandardCharsets.UTF_8)
        )
        val signature = "signature"
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.hasAttachedUser() } returns false
        every { hyperPlayer.logLabel } returns "BedrockPlayer"

        val cacheRepository = mockk<ProfileSkinCacheRepository>(relaxed = true)
        every { cacheRepository.findLatestBySourceHash(any()) } returns null
        every { cacheRepository.create(any()) } answers { firstArg() }
        val bindingService = mockk<ProfileSkinBindingService>(relaxed = true)
        val runtimeCache = mockk<ProfileSkinRuntimeCache>(relaxed = true)
        val restorer = mockk<ProfileSkinRestorer>(relaxed = true)
        val userService = mockk<HyperZoneUserService>(relaxed = true)
        val playerAccessor = mockk<HyperZonePlayerAccessor>(relaxed = true)
        val broadcaster = mockk<ProfileSkinUpdateBroadcaster>(relaxed = true)

        val service = ProfileSkinService(
            config = ProfileSkinConfig(),
            cacheRepository = cacheRepository,
            bindingService = bindingService,
            runtimeCache = runtimeCache,
            restorer = restorer,
            userService = userService,
            playerAccessor = playerAccessor,
            updateBroadcaster = broadcaster,
        )
        val profile = GameProfile(
            UUID.fromString("11111111-1111-1111-1111-111111111111"),
            "BedrockPlayer",
            listOf(GameProfile.Property("textures", value, signature)),
        )

        service.onPreprocess(
            ProfileSkinPreprocessEvent(
                hyperZonePlayer = hyperPlayer,
                authenticatedProfile = profile,
                entryId = "floodgate",
                serverUrl = "floodgate",
            )
        )

        verify(exactly = 1) { runtimeCache.markResolved(hyperPlayer, ProfileSkinTextures(value, signature)) }
        verify(exactly = 0) { broadcaster.broadcastSkinUpdate(any()) }
        verify(atLeast = 1) { hyperPlayer.sendMessage(any()) }
    }
}
