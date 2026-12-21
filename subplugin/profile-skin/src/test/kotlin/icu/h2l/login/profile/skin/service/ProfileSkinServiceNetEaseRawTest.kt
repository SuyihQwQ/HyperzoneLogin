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
 */

package icu.h2l.login.profile.skin.service

import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.profile.skin.config.ProfileSkinConfig
import icu.h2l.login.profile.skin.data.ProfileSkinTextures
import icu.h2l.login.profile.skin.db.ProfileSkinCacheRepository
import icu.h2l.login.profile.skin.net.ProfileSkinRestorer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test

class ProfileSkinServiceNetEaseRawTest {
    @Test
    fun `raw NetEase skin uploads through MineSkin and broadcasts without chat prompts`() {
        val hyperPlayer = mockk<HyperZonePlayer>(relaxed = true)
        every { hyperPlayer.hasAttachedUser() } returns true
        every { hyperPlayer.logLabel } returns "NetEasePlayer"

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

        service.acceptRawBedrockSkin(hyperPlayer, png, "slim")
        verify(exactly = 1) { restorer.restoreUploaded(any(), any()) }
        service.close()
    }
}
