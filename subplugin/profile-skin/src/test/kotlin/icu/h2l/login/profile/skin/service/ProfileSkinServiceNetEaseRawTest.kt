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

import com.velocitypowered.api.proxy.Player
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.player.ProfileSkinReadinessRegistry
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.profile.skin.config.ProfileSkinConfig
import icu.h2l.login.profile.skin.data.ProfileSkinTextures
import icu.h2l.login.profile.skin.db.ProfileSkinCacheRepository
import icu.h2l.login.profile.skin.net.ProfileSkinRestorer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.Optional
import java.util.UUID

class ProfileSkinServiceNetEaseRawTest {
    @AfterEach
    fun tearDown() {
        ProfileSkinReadinessRegistry.clearAll()
    }

    @Test
    fun `raw NetEase skin uploads through MineSkin and broadcasts without chat prompts`() {
        val playerUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.hasAttachedUser() } returns true
        every { hyperPlayer.logLabel } returns "NetEasePlayer"
        every { hyperPlayer.loginIdentity } returns ClientLoginIdentity("NetEasePlayer", playerUuid)
        val proxyPlayer = mockk<Player>(relaxed = true)
        every { proxyPlayer.isActive } returns true
        every { proxyPlayer.currentServer } returns Optional.empty()
        every { hyperPlayer.getProxyPlayerOrNull() } returns proxyPlayer

        val cacheRepository = mockk<ProfileSkinCacheRepository>(relaxed = true)
        every { cacheRepository.findLatestBySourceHash(any()) } returns null
        every { cacheRepository.findBySourceHash(any()) } returns null
        every { cacheRepository.create(any()) } answers { firstArg() }
        val bindingService = mockk<ProfileSkinBindingService>(relaxed = true)
        val runtimeCache = mockk<ProfileSkinRuntimeCache>(relaxed = true)
        val restorer = mockk<ProfileSkinRestorer>(relaxed = true)
        val restored = ProfileSkinTextures("texture-value", "signature")
        every { restorer.restoreUploaded(any(), any()) } returns restored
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
        val png = byteArrayOf(1, 2, 3, 4)
        service.acceptRawBedrockSkin(hyperPlayer, png, "slim")

        verify(exactly = 1) { restorer.restoreUploaded(png, "slim") }
        verify(exactly = 1) { runtimeCache.markResolved(hyperPlayer, restored) }
        verify(exactly = 1) { broadcaster.broadcastSkinUpdate(hyperPlayer) }
        verify(exactly = 0) { hyperPlayer.sendMessage(any()) }
        assertEquals(ProfileSkinReadinessRegistry.State.COMPLETED, ProfileSkinReadinessRegistry.state(playerUuid))

        service.acceptRawBedrockSkin(hyperPlayer, png, "slim")
        verify(exactly = 1) { restorer.restoreUploaded(any(), any()) }
        service.close()
    }

    @Test
    fun `late raw skin retries broadcast until proxy profile is updated`() {
        val playerUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.hasAttachedUser() } returns true
        every { hyperPlayer.logLabel } returns "NetEasePlayer"
        every { hyperPlayer.loginIdentity } returns ClientLoginIdentity("NetEasePlayer", playerUuid)
        val proxyPlayer = mockk<Player>(relaxed = true)
        every { proxyPlayer.isActive } returns true
        every { proxyPlayer.currentServer } returns Optional.empty()
        every { hyperPlayer.getProxyPlayerOrNull() } returns proxyPlayer

        val cacheRepository = mockk<ProfileSkinCacheRepository>(relaxed = true)
        every { cacheRepository.findLatestBySourceHash(any()) } returns null
        every { cacheRepository.findBySourceHash(any()) } returns null
        every { cacheRepository.create(any()) } answers { firstArg() }
        val bindingService = mockk<ProfileSkinBindingService>(relaxed = true)
        val runtimeCache = mockk<ProfileSkinRuntimeCache>(relaxed = true)
        val restorer = mockk<ProfileSkinRestorer>(relaxed = true)
        val restored = ProfileSkinTextures("texture-value", "signature")
        every { restorer.restoreUploaded(any(), any()) } returns restored
        val userService = mockk<HyperZoneUserService>(relaxed = true)
        val playerAccessor = mockk<HyperZonePlayerAccessor>(relaxed = true)
        val broadcaster = mockk<ProfileSkinUpdateBroadcaster>(relaxed = true)
        every { broadcaster.broadcastSkinUpdate(hyperPlayer) } returnsMany listOf(false, true)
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

        service.acceptRawBedrockSkin(hyperPlayer, byteArrayOf(1, 2, 3, 4), "classic")
        assertEquals(ProfileSkinReadinessRegistry.State.RECEIVED, ProfileSkinReadinessRegistry.state(playerUuid))
        verify(exactly = 1) { broadcaster.broadcastSkinUpdate(hyperPlayer) }

        service.retryPendingSkinBroadcasts(hyperPlayer)
        assertEquals(ProfileSkinReadinessRegistry.State.COMPLETED, ProfileSkinReadinessRegistry.state(playerUuid))
        verify(exactly = 2) { broadcaster.broadcastSkinUpdate(hyperPlayer) }
        service.close()
    }

    @Test
    fun `raw NetEase skin failure marks readiness failed`() {
        val playerUuid = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.hasAttachedUser() } returns true
        every { hyperPlayer.logLabel } returns "NetEasePlayer"
        every { hyperPlayer.loginIdentity } returns ClientLoginIdentity("NetEasePlayer", playerUuid)
        val cacheRepository = mockk<ProfileSkinCacheRepository>(relaxed = true)
        every { cacheRepository.findBySourceHash(any()) } returns null
        val bindingService = mockk<ProfileSkinBindingService>(relaxed = true)
        val runtimeCache = mockk<ProfileSkinRuntimeCache>(relaxed = true)
        val restorer = mockk<ProfileSkinRestorer>(relaxed = true)
        every { restorer.restoreUploaded(any(), any()) } throws IllegalStateException("MineSkin unavailable")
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

        assertThrows(IllegalStateException::class.java) {
            service.acceptRawBedrockSkin(hyperPlayer, byteArrayOf(1, 2, 3, 4), "classic")
        }
        assertEquals(ProfileSkinReadinessRegistry.State.FAILED, ProfileSkinReadinessRegistry.state(playerUuid))
        verify(exactly = 0) { broadcaster.broadcastSkinUpdate(any()) }
        service.close()
    }
}
