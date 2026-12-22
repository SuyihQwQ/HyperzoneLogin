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

package icu.h2l.login.auth.floodgate.service

import com.velocitypowered.api.proxy.Player
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.db.InGameProfile
import icu.h2l.api.db.User
import icu.h2l.api.message.HyperZoneMessageService
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.profile.HyperZoneCredential
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.floodgate.config.FloodgateAuthConfig
import icu.h2l.login.auth.floodgate.credential.FloodgateHyperZoneCredential
import icu.h2l.login.auth.floodgate.api.db.FloodgateAuthEntry
import icu.h2l.login.auth.floodgate.db.FloodgateAuthRepository
import io.mockk.*
import io.netty.channel.Channel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.*

class FloodgateAuthServiceTest {
    private lateinit var api: HyperZoneApi
    private lateinit var playerAccessor: HyperZonePlayerAccessor
    private lateinit var floodgateApiHolder: FakeFloodgateApiHolder
    private lateinit var userService: HyperZoneUserService
    private lateinit var sessionHolder: FloodgateSessionHolder
    private lateinit var repository: FloodgateAuthRepository
    private lateinit var service: FloodgateAuthService
    private lateinit var channel: Channel
    private lateinit var player: Player
    private lateinit var createdLoginPlayer: HyperZonePlayer

    @BeforeEach
    fun setUp() {
        api = mockk(relaxed = true)
        playerAccessor = mockk()
        floodgateApiHolder = FakeFloodgateApiHolder()
        userService = mockk()
        sessionHolder = FloodgateSessionHolder()
        repository = FakeFloodgateAuthRepository()
        channel = mockk()
        player = mockk(relaxed = true)
        createdLoginPlayer = mockk(relaxed = true)
        every { createdLoginPlayer.logLabel } returns "BedrockUser"
        HyperZoneMessageServiceProvider.bind(mockk<HyperZoneMessageService>(relaxed = true))

        every { api.hyperZonePlayers } returns playerAccessor
        every { userService.getUserByGameUuid(any()) } returns null
        every { userService.findInGameProfileByUuid(any()) } returns null
        every { playerAccessor.getByChannel(channel) } throws IllegalStateException("not created yet")
        every { playerAccessor.create(channel, any(), any(), any()) } returns createdLoginPlayer

        service = FloodgateAuthService(
            api = api,
            floodgateApiHolder = floodgateApiHolder,
            sessionHolder = sessionHolder,
            repository = repository,
            userService = userService
        )
    }

    @AfterEach
    fun tearDown() {
        FloodgateAutoBindGuard.clearAll()
    }

    @Test
    fun `explicit unbind suppression prevents auto bind back to old profile`() {
        val userUuid = UUID.fromString("55555555-5555-5555-5555-555555555555")
        val xuid = 5555555555555555L
        val oldUserUUID = UUID.fromString("66666666-6666-6666-6666-666666666666")
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        every { userService.getUserByGameUuid(userUuid) } returns User(oldUserUUID)
        every { userService.canCreateUser(any<HyperZoneCredential>()) } returns false
        FloodgateAutoBindGuard.suppress(xuid)

        val acceptResult = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)
        val result = service.complete(channel, player, "BedrockUser")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertTrue(result.passed)
        val credential = result.credential as FloodgateHyperZoneCredential
        assertNull(credential.getBoundUserUUID())
        assertNull(repository.findProfileIdByXuid(xuid))
        verify(exactly = 0) { userService.createUser(any<HyperZoneCredential>()) }
    }

    @Test
    fun `floodgate credential unbind suppresses auto bind and bind clears it`() {
        val userUuid = UUID.fromString("77777777-7777-7777-7777-777777777777")
        val userUUID = UUID.fromString("88888888-8888-8888-8888-888888888888")
        val xuid = 7777777777777777L
        val mockRepository = mockk<FloodgateAuthRepository>()
        every { mockRepository.deleteByXuid(xuid, userUUID) } returns true
        every { mockRepository.getByXuid(xuid) } returns null
        every { mockRepository.getByProfileId(userUUID) } returns null
        every { mockRepository.create("BedrockUser", xuid, userUUID) } returns true
        every { mockRepository.updateGameUuid(xuid, userUuid) } returns true
        val credential = FloodgateHyperZoneCredential(
            repository = mockRepository,
            trustedName = "BedrockUser",
            trustedUuid = userUuid,
            xuid = xuid,
            suggestedProfileCreateUuid = null,
            knownUserUUID = userUUID,
        )

        assertTrue(credential.unbind(userUUID))
        assertTrue(FloodgateAutoBindGuard.isSuppressed(xuid))

        assertTrue(credential.bind(userUUID))
        assertFalse(FloodgateAutoBindGuard.isSuppressed(xuid))
    }

    @Test
    fun `acceptInitialProfile returns NotFloodgate when api does not trust uuid`() {
        val userUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val xuid = 1111111111111111L

        val result = service.acceptInitialProfile(channel, "BedrockUser", userUuid, xuid)

        assertSame(FloodgateAuthService.VerifyResult.NotFloodgate, result)
        assertNull(sessionHolder.get(channel))
        verify(exactly = 0) { playerAccessor.create(any(), any(), any(), any()) }
    }

    @Test
    fun `acceptInitialProfile strips default floodgate prefix by default`() {
        val userUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val xuid = 2222222222222222L
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid

        val result = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)

        assertSame(FloodgateAuthService.VerifyResult.Accepted, result)
        val remembered = sessionHolder.get(channel)
        assertNotNull(remembered)
        assertEquals("BedrockUser", remembered!!.userName)
        assertEquals(userUuid, remembered.userUUID)
        assertEquals(xuid, remembered.xuid)
        verify(exactly = 1) { playerAccessor.create(channel, "BedrockUser", userUuid, true) }
    }

    @Test
    fun `acceptInitialProfile keeps prefix when strip config is disabled`() {
        val userUuid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val xuid = 1234567890123456L
        val disabledSessionHolder = FloodgateSessionHolder()
        val disabledConfig = FloodgateAuthConfig().apply { stripUsernamePrefix = false }
        val disabledService = FloodgateAuthService(
            api = api,
            floodgateApiHolder = floodgateApiHolder,
            sessionHolder = disabledSessionHolder,
            repository = repository,
            config = disabledConfig,
            userService = userService
        )
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid

        val result = disabledService.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)

        assertSame(FloodgateAuthService.VerifyResult.Accepted, result)
        val remembered = disabledSessionHolder.get(channel)
        assertNotNull(remembered)
        assertEquals(".BedrockUser", remembered!!.userName)
        verify(exactly = 1) { playerAccessor.create(channel, ".BedrockUser", userUuid, true) }
    }

    @Test
    fun `complete submits floodgate credential verifies player and clears normalized session`() {
        val userUuid = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val xuid = 3333333333333333L
        val userUUID = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val resolvedUser = User(userUUID)
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        // 服务现在通过凭证与 ProfileService 交互；按凭证渠道参数匹配模拟行为
        every { userService.canCreateUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "BedrockUser" && it.getSuggestedGameUuid() == userUuid
        }) } returns true
        every { userService.createUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "BedrockUser" && it.getSuggestedGameUuid() == userUuid
        }) } returns resolvedUser

        val acceptResult = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)

        val result = service.complete(channel, player, "BedrockUser")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertTrue(result.passed)
        assertNull(result.userMessage)
        assertNull(sessionHolder.get(channel))
        val credential = result.credential as FloodgateHyperZoneCredential
        assertEquals(userUUID, credential.getBoundUserUUID())
        assertTrue(credential.matches(userUuid))
        assertEquals(userUUID, result.userUUIDHint)
        assertEquals(userUUID, repository.findProfileIdByXuid(xuid))
        verify(exactly = 1) { userService.canCreateUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "BedrockUser" && it.getSuggestedGameUuid() == userUuid
        }) }
        verify(exactly = 1) { userService.createUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "BedrockUser" && it.getSuggestedGameUuid() == userUuid
        }) }
    }

    @Test
    fun `complete auto binds floodgate account when uuid matches an existing in-game profile`() {
        val userUuid = UUID.fromString("77777777-7777-7777-7777-777777777777")
        val xuid = 7777777777777777L
        val linkedUserUUID = UUID.fromString("88888888-8888-8888-8888-888888888888")
        val linkedProfile = User(linkedUserUUID)
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        every { userService.getUserByGameUuid(userUuid) } returns linkedProfile
        every { userService.validateInGameProfileCandidate(linkedUserUUID, any()) } returns null

        val acceptResult = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)
        val result = service.complete(channel, player, "BedrockUser")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertTrue(result.passed)
        assertEquals(linkedUserUUID, result.userUUIDHint)
        assertEquals(linkedUserUUID, repository.findProfileIdByXuid(xuid))
        verify(exactly = 0) { userService.createUser(any<HyperZoneCredential>()) }
    }

    @Test
    fun `complete auto binds when identity already exists on the linked user`() {
        val userUuid = UUID.fromString("99999999-9999-4999-8999-999999999999")
        val xuid = 9999999999999999L
        val linkedUserUUID = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        val linkedProfile = User(linkedUserUUID)
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        every { userService.getUserByGameUuid(userUuid) } returns linkedProfile
        every { userService.findInGameProfileByUuid(userUuid) } returns InGameProfile(
            id = UUID.randomUUID(),
            userUUID = linkedUserUUID,
            name = "BedrockUser",
            uuid = userUuid,
        )

        val acceptResult = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)
        val result = service.complete(channel, player, "BedrockUser")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertTrue(result.passed)
        assertEquals(linkedUserUUID, result.userUUIDHint)
        assertEquals(linkedUserUUID, repository.findProfileIdByXuid(xuid))
        verify(exactly = 0) { userService.validateInGameProfileCandidate(any(), any()) }
        verify(exactly = 0) { userService.createUser(any<HyperZoneCredential>()) }
    }

    @Test
    fun `complete passes null to profile resolve when floodgate uuid passthrough is disabled`() {
        val userUuid = UUID.fromString("55555555-5555-5555-5555-555555555555")
        val xuid = 5555555555555555L
        val userUUID = UUID.fromString("66666666-6666-6666-6666-666666666666")
        val resolvedUser = User(userUUID)
        val disabledConfig = FloodgateAuthConfig().apply { passFloodgateUuidToProfileResolve = false }
        val disabledService = FloodgateAuthService(
            api = api,
            floodgateApiHolder = floodgateApiHolder,
            sessionHolder = sessionHolder,
            repository = repository,
            config = disabledConfig,
            userService = userService
        )

        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        // 服务现在通过凭证与 ProfileService 交互；uuid passthrough 关闭时凭证建议 UUID 应为 null
        every { userService.canCreateUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "BedrockUser" && it.getSuggestedGameUuid() == null
        }) } returns true
        every { userService.createUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "BedrockUser" && it.getSuggestedGameUuid() == null
        }) } returns resolvedUser

        val acceptResult = disabledService.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)

        val result = disabledService.complete(channel, player, "BedrockUser")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertTrue(result.passed)
        assertEquals(userUUID, repository.findProfileIdByXuid(xuid))
        verify(exactly = 1) { userService.canCreateUser(match<HyperZoneCredential> {
            it.getSuggestedGameUuid() == null
        }) }
        verify(exactly = 1) { userService.createUser(match<HyperZoneCredential> {
            it.getSuggestedGameUuid() == null
        }) }
        verify(exactly = 0) { userService.createUser(match<HyperZoneCredential> {
            it.getSuggestedGameUuid() == userUuid
        }) }
    }

    @Test
    fun `complete reuses repository binding before creating profile`() {
        val userUuid = UUID.fromString("77777777-7777-7777-7777-777777777777")
        val xuid = 7777777777777777L
        val userUUID = UUID.fromString("88888888-8888-8888-8888-888888888888")
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        repository.create("oldname", xuid, userUUID)

        val acceptResult = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)

        val result = service.complete(channel, player, "BedrockUser")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertTrue(result.passed)
        assertEquals(userUUID, (result.credential as FloodgateHyperZoneCredential).getBoundUserUUID())
        assertEquals(userUUID, repository.findProfileIdByXuid(xuid))
        assertEquals("BedrockUser", repository.getByXuid(xuid)?.name)
        verify(exactly = 0) { userService.createUser(any<HyperZoneCredential>()) }
    }

    @Test
    fun `complete blocks login instead of silently merging conflicting xuid binding`() {
        val javaUuid = UUID.fromString("102c37d6-c5e4-42ea-8408-cdfcfa397090")
        val xuid = 1234567890123456L
        val sourceUserUUID = UUID.fromString("b058452d-99d7-47ce-a6cb-9bebe6769414")
        val targetUserUUID = UUID.fromString("d0a8b119-1c3b-484b-9e0e-f416ac614a95")
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += javaUuid
        repository.create("oldname", xuid, sourceUserUUID)
        every { userService.findInGameProfileByUuid(javaUuid) } returns InGameProfile(
            id = UUID.randomUUID(),
            userUUID = targetUserUUID,
            name = "ksqeib",
            uuid = javaUuid,
        )

        val acceptResult = service.acceptInitialProfile(channel, ".ksqeib", javaUuid, xuid)
        val result = service.complete(channel, player, "ksqeib")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertFalse(result.passed)
        assertNotNull(result.userMessage)
        assertEquals(sourceUserUUID, repository.findProfileIdByXuid(xuid))
        verify(exactly = 0) { userService.mergeUsers(any(), any()) }
        verify(exactly = 0) { userService.createUser(any<HyperZoneCredential>()) }
    }

    @Test
    fun `acceptInitialProfile fails when login player cannot be initialized`() {
        val userUuid = UUID.fromString("12121212-1212-4121-8121-121212121212")
        val xuid = 1212121212121212L
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        every { playerAccessor.create(channel, any(), any(), any()) } throws IllegalStateException("boom")

        val result = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)

        assertTrue(result is FloodgateAuthService.VerifyResult.Failed)
        assertNull(sessionHolder.get(channel))
    }

    @Test
    fun `complete reports handled failure when existing binding conflicts with auto bind`() {
        val userUuid = UUID.fromString("13131313-1313-4131-8131-131313131313")
        val xuid = 1313131313131313L
        val sourceUserUUID = UUID.fromString("14141414-1414-4141-8141-141414141414")
        val targetUserUUID = UUID.fromString("15151515-1515-4151-8151-151515151515")
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        repository.create("oldname", xuid, sourceUserUUID)
        every { userService.findInGameProfileByUuid(userUuid) } returns InGameProfile(
            id = UUID.randomUUID(),
            userUUID = targetUserUUID,
            name = "BedrockUser",
            uuid = userUuid,
        )

        service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)
        val result = service.complete(channel, player, "BedrockUser")

        assertTrue(result.handled)
        assertFalse(result.passed)
        assertFalse(result.disconnectOnFailure)
        assertNotNull(result.userMessage)
        verify(exactly = 0) { userService.mergeUsers(any(), any()) }
    }

    @Test
    fun `complete submits unbound credential when profile creation is blocked`() {
        val userUuid = UUID.fromString("16161616-1616-4161-8161-161616161616")
        val xuid = 1616161616161616L
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        every { userService.canCreateUser(any()) } returns false

        val acceptResult = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)
        val result = service.complete(channel, player, "BedrockUser")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertTrue(result.passed)
        assertNull(result.userUUIDHint)
        val credential = requireNotNull(result.credential)
        assertEquals(null, credential.getBoundUserUUID())
        assertEquals("BedrockUser", credential.getRegistrationName())
        assertNull(repository.findProfileIdByXuid(xuid))
        assertNotNull(sessionHolder.get(channel), "pending-bind should keep the floodgate session for retries")
        verify(exactly = 0) { userService.createUser(any<HyperZoneCredential>()) }

        // 等待区自动重派发再次调用 complete() 时仍应得到待绑定凭证，而不是失败。
        val retried = service.complete(channel, player, "BedrockUser")
        assertTrue(retried.passed)
        val retriedCredential = requireNotNull(retried.credential)
        assertEquals(null, retriedCredential.getBoundUserUUID())
    }

    @Test
    fun `complete uses renamed registration name from waiting-area session`() {
        val userUuid = UUID.fromString("17171717-1717-4171-8171-171717171717")
        val xuid = 1717171717171717L
        val userUUID = UUID.fromString("18181818-1818-4181-8181-181818181818")
        val resolvedUser = User(userUUID)
        floodgateApiHolder.configuredPlayerPrefix = "."
        floodgateApiHolder.trustedUuids += userUuid
        every { createdLoginPlayer.registrationName } returns "NewName"
        every { userService.canCreateUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "NewName"
        }) } returns true
        every { userService.createUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "NewName"
        }) } returns resolvedUser

        val acceptResult = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)
        val result = service.complete(channel, player, "BedrockUser")

        assertSame(FloodgateAuthService.VerifyResult.Accepted, acceptResult)
        assertTrue(result.handled)
        assertTrue(result.passed)
        assertEquals(userUUID, result.userUUIDHint)
        assertEquals("NewName", result.credential?.getRegistrationName())
        assertEquals(userUUID, repository.findProfileIdByXuid(xuid))
        assertEquals("NewName", repository.getByXuid(xuid)?.name)
        verify(exactly = 1) { userService.createUser(match<HyperZoneCredential> {
            it.getRegistrationName() == "NewName"
        }) }
    }

    @Test
    fun `acceptInitialProfile strips custom floodgate prefix returned by api`() {
        val userUuid = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val xuid = 8888888888888888L
        floodgateApiHolder.configuredPlayerPrefix = "fg_"
        floodgateApiHolder.trustedUuids += userUuid

        val result = service.acceptInitialProfile(channel, "fg_BedrockUser", userUuid, xuid)

        assertSame(FloodgateAuthService.VerifyResult.Accepted, result)
        assertEquals("BedrockUser", sessionHolder.get(channel)?.userName)
        verify(exactly = 1) { playerAccessor.create(channel, "BedrockUser", userUuid, true) }
    }

    @Test
    fun `acceptInitialProfile keeps username unchanged when floodgate api prefix is blank`() {
        val userUuid = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")
        val xuid = 9999999999999999L
        floodgateApiHolder.configuredPlayerPrefix = ""
        floodgateApiHolder.trustedUuids += userUuid

        val result = service.acceptInitialProfile(channel, ".BedrockUser", userUuid, xuid)

        assertSame(FloodgateAuthService.VerifyResult.Accepted, result)
        assertEquals(".BedrockUser", sessionHolder.get(channel)?.userName)
        verify(exactly = 1) { playerAccessor.create(channel, ".BedrockUser", userUuid, true) }
    }

    @Test
    fun `complete returns unhandled when neither floodgate session nor credential exists`() {
        val result = service.complete(channel, player, "BedrockUser")

        assertFalse(result.handled)
        assertFalse(result.passed)
    }


    private class FakeFloodgateApiHolder : FloodgateApiHolder(mockk(relaxed = true)) {
        val trustedUuids = mutableSetOf<UUID>()
        var configuredPlayerPrefix: String = "."

        override fun isFloodgatePlayer(uuid: UUID): Boolean {
            return uuid in trustedUuids
        }

        override fun getPlayerPrefix(): String {
            return configuredPlayerPrefix
        }
    }

    private class FakeFloodgateAuthRepository : FloodgateAuthRepository(mockk(relaxed = true), mockk(relaxed = true)) {
        private val entriesByXuid = linkedMapOf<Long, FloodgateAuthEntry>()
        private var nextId = 1

        override fun getByXuid(xuid: Long): FloodgateAuthEntry? {
            return entriesByXuid[xuid]
        }

        override fun getByProfileId(userUUID: UUID): FloodgateAuthEntry? {
            return entriesByXuid.values.firstOrNull { it.userUUID == userUUID }
        }

        override fun findProfileIdByXuid(xuid: Long): UUID? {
            return entriesByXuid[xuid]?.userUUID
        }

        override fun create(name: String, xuid: Long, userUUID: UUID): Boolean {
            val displayName = name.trim()
            if (entriesByXuid.containsKey(xuid) || getByProfileId(userUUID) != null) {
                return false
            }
            entriesByXuid[xuid] = FloodgateAuthEntry(nextId++, displayName, xuid, userUUID)
            return true
        }

        override fun updateEntryName(xuid: Long, newName: String): Boolean {
            val existing = entriesByXuid[xuid] ?: return false
            entriesByXuid[xuid] = existing.copy(name = newName.trim())
            return true
        }

        override fun updateGameUuid(xuid: Long, gameUuid: UUID): Boolean {
            val existing = entriesByXuid[xuid] ?: return false
            entriesByXuid[xuid] = existing.copy(gameUuid = gameUuid)
            return true
        }

        override fun migrateUserBindings(sourceUserUUID: UUID, targetUserUUID: UUID): Boolean {
            if (sourceUserUUID == targetUserUUID) {
                return true
            }
            val targetEntry = entriesByXuid.values.firstOrNull { it.userUUID == targetUserUUID }
            val sourceEntry = entriesByXuid.values.firstOrNull { it.userUUID == sourceUserUUID } ?: return true
            if (targetEntry == null) {
                entriesByXuid[sourceEntry.xuid] = sourceEntry.copy(userUUID = targetUserUUID)
            } else {
                entriesByXuid.remove(sourceEntry.xuid)
            }
            return true
        }
    }
}


