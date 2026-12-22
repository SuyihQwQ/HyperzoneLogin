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

package icu.h2l.login.auth.offline.listener

import icu.h2l.api.db.InGameProfile
import icu.h2l.api.db.User
import icu.h2l.api.event.connection.ResolveLoginSuccessIdentityEvent
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.offline.api.db.OfflineAuthEntry
import icu.h2l.login.auth.offline.db.OfflineAuthRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID

class OfflineLoginIdentityResolveListenerTest {
    private val offlineUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val targetUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val userUuid = UUID.fromString("33333333-3333-3333-3333-333333333333")

    @Test
    fun `resolves bound active profile identity for offline bridge login`() {
        val repository = mockk<OfflineAuthRepository>()
        val userService = mockk<HyperZoneUserService>()
        val entry = mockk<OfflineAuthEntry>(relaxed = true)
        every { entry.userUUID } returns userUuid
        every { repository.getByName("steve") } returns entry
        every { userService.getUser(userUuid) } returns User(userUuid)
        every { userService.getActiveInGameProfile(userUuid) } returns InGameProfile(
            id = UUID.randomUUID(),
            userUUID = userUuid,
            name = "Steve",
            uuid = targetUuid,
        )

        val event = ResolveLoginSuccessIdentityEvent(
            hyperZonePlayer = offlinePlayer(),
            loginIdentity = ClientLoginIdentity("Steve", offlineUuid),
        )
        OfflineLoginIdentityResolveListener(repository, userService).onResolveLoginSuccessIdentity(event)

        assertEquals(ClientLoginIdentity("Steve", targetUuid), event.resolvedIdentity)
    }

    @Test
    fun `skips online players to avoid resolving same-name offline accounts`() {
        val repository = mockk<OfflineAuthRepository>()
        val userService = mockk<HyperZoneUserService>()
        val event = ResolveLoginSuccessIdentityEvent(
            hyperZonePlayer = offlinePlayer(online = true),
            loginIdentity = ClientLoginIdentity("Steve", offlineUuid),
        )

        OfflineLoginIdentityResolveListener(repository, userService).onResolveLoginSuccessIdentity(event)

        assertNull(event.resolvedIdentity)
        verify(exactly = 0) { repository.getByName(any()) }
    }

    @Test
    fun `leaves unbound offline login unresolved`() {
        val repository = mockk<OfflineAuthRepository>()
        val userService = mockk<HyperZoneUserService>()
        every { repository.getByName("steve") } returns null
        val event = ResolveLoginSuccessIdentityEvent(
            hyperZonePlayer = offlinePlayer(),
            loginIdentity = ClientLoginIdentity("Steve", offlineUuid),
        )

        OfflineLoginIdentityResolveListener(repository, userService).onResolveLoginSuccessIdentity(event)

        assertNull(event.resolvedIdentity)
    }

    private fun offlinePlayer(online: Boolean = false): HyperZonePlayer {
        val player = mockk<HyperZonePlayer>(relaxed = true)
        every { player.isOnlinePlayer } returns online
        return player
    }
}
