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

package icu.h2l.login.auth.online.service

import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.util.GameProfile
import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.api.db.User
import icu.h2l.api.db.table.UserTable
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.profile.HyperZoneCredential
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.online.config.EntryConfig
import icu.h2l.login.auth.online.db.EntryBindingStore
import icu.h2l.login.auth.online.db.EntryRecord
import icu.h2l.login.auth.online.db.EntryTableManager
import icu.h2l.login.auth.online.credential.YggdrasilHyperZoneCredential
import icu.h2l.login.auth.online.manager.EntryConfigManager
import icu.h2l.login.auth.online.record.YggdrasilAuthResult
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.*

class YggdrasilCredentialServiceTest {
    private lateinit var entryConfigManager: EntryConfigManager
    private lateinit var userService: RecordingProfileService
    private lateinit var entryStore: FakeEntryBindingStore
    private lateinit var service: YggdrasilCredentialService

    @BeforeEach
    fun setUp() {
        val databaseManager = object : HyperZoneDatabaseManager {
            override val tablePrefix: String = ""

            override fun <T> executeTransaction(statement: () -> T): T {
                return statement()
            }
        }
        val entryTableManager = EntryTableManager(
            databaseManager = databaseManager,
            tablePrefix = "",
            userTable = UserTable()
        )
        val proxyServer = interfaceStub(ProxyServer::class.java)

        entryConfigManager = EntryConfigManager(
            dataDirectory = Files.createTempDirectory("auth-yggd-test"),
            proxyServer = proxyServer
        )
        userService = RecordingProfileService()
        entryStore = FakeEntryBindingStore()

        service = YggdrasilCredentialService(
            entryConfigManager = entryConfigManager,
            userService = userService,
            entryDatabaseHelper = entryStore
        )
    }

    @AfterEach
    fun tearDown() {
        YggdrasilUnbindGuard.clearAll()
    }

    @Test
    fun `explicit unbind suppression prevents link group auto binding`() {
        val authenticatedUuid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val oldUserUUID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val newUserUUID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")
        val handler = RecordingHyperZonePlayer()
        setConfigs(
            entryConfig("mojang", true),
            entryConfig("littleskin", true),
        )
        entryStore.records += EntryRecord("littleskin", "Steve", authenticatedUuid, oldUserUUID)
        userService.allowResolve("Steve", authenticatedUuid, User(newUserUUID))
        YggdrasilUnbindGuard.suppress("mojang", authenticatedUuid)

        val result = successResult("mojang", "Steve", authenticatedUuid)
        val preparation = service.prepareCredentialForSuccessfulAuth(handler, result)

        assertNull(preparation.failureReason)
        assertNull(preparation.boundUserUUID)
        assertFalse(preparation.linkGroupBinding)
        assertTrue(preparation.createAllowed)

        val commit = service.commitPreparedAuth(handler, result, preparation)

        assertNull(commit.failureReason)
        assertEquals(newUserUUID, commit.credentialToSubmit?.getBoundUserUUID())
        assertTrue(entryStore.records.any { it.entryId == "mojang" && it.userUUID == newUserUUID })
        assertFalse(YggdrasilUnbindGuard.isSuppressed("mojang", authenticatedUuid))
    }

    @Test
    fun `yggdrasil credential unbind suppresses link group and bind clears it`() {
        val authenticatedUuid = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd")
        val userUUID = UUID.fromString("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee")
        entryStore.records += EntryRecord("mojang", "Steve", authenticatedUuid, userUUID)
        val credential = YggdrasilHyperZoneCredential(
            entryDatabaseHelper = entryStore,
            entryId = "mojang",
            authenticatedName = "Steve",
            authenticatedUUID = authenticatedUuid,
            suggestedProfileCreateUuid = null,
            knownUserUUID = userUUID,
        )

        assertTrue(credential.unbind(userUUID))
        assertTrue(YggdrasilUnbindGuard.isSuppressed("mojang", authenticatedUuid))

        assertTrue(credential.bind(userUUID))
        assertFalse(YggdrasilUnbindGuard.isSuppressed("mojang", authenticatedUuid))
    }

    @Test
    fun `ensureCredential honors entry specific yggdrasil uuid passthrough setting`() {
        val enabledUuid = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val disabledUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val enabledProfileId = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val disabledProfileId = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val enabledHandler = RecordingHyperZonePlayer()
        val disabledHandler = RecordingHyperZonePlayer()

        setConfigs(
            entryConfig("mojang", true),
            entryConfig("elyby", false)
        )
        userService.allowResolve("EnabledUser", enabledUuid, User(enabledProfileId))
        userService.allowResolve("DisabledUser", null, User(disabledProfileId))

        val enabledResult = successResult(entryId = "mojang", userName = "EnabledUser", uuid = enabledUuid)
        val disabledResult = successResult(entryId = "elyby", userName = "DisabledUser", uuid = disabledUuid)
        val enabledPreparation = service.prepareCredentialForSuccessfulAuth(enabledHandler, enabledResult)
        val disabledPreparation = service.prepareCredentialForSuccessfulAuth(disabledHandler, disabledResult)

        // prepare 阶段只读：只查询建档可行性，不创建 User / 不写 Entry。
        assertNull(enabledPreparation.failureReason)
        assertNull(disabledPreparation.failureReason)
        assertEquals(
            listOf(
                ResolveRequest("EnabledUser", enabledUuid),
                ResolveRequest("DisabledUser", null)
            ),
            userService.canCreateCalls
        )
        assertTrue(userService.createCalls.isEmpty())
        assertTrue(entryStore.records.isEmpty())

        // 提交阶段才显式写库：创建 User + 写入 Entry 绑定。
        val enabledCommit = service.commitPreparedAuth(enabledHandler, enabledResult, enabledPreparation)
        val disabledCommit = service.commitPreparedAuth(disabledHandler, disabledResult, disabledPreparation)

        assertNull(enabledCommit.failureReason)
        assertNull(disabledCommit.failureReason)
        assertEquals(enabledProfileId, enabledCommit.credentialToSubmit?.getBoundUserUUID())
        assertEquals(disabledProfileId, disabledCommit.credentialToSubmit?.getBoundUserUUID())
        assertEquals(
            listOf(
                ResolveRequest("EnabledUser", enabledUuid),
                ResolveRequest("DisabledUser", null)
            ),
            userService.createCalls
        )
        assertEquals(
            listOf(
                EntryRecord("mojang", "EnabledUser", enabledUuid, enabledProfileId),
                EntryRecord("elyby", "DisabledUser", disabledUuid, disabledProfileId),
            ),
            entryStore.records
        )
    }

    @Test
    fun `ensureCredential falls back to passthrough when entry config is missing`() {
        val authenticatedUuid = UUID.fromString("55555555-5555-5555-5555-555555555555")
        val userUUID = UUID.fromString("66666666-6666-6666-6666-666666666666")
        val handler = RecordingHyperZonePlayer()

        setConfigs(entryConfig("other", false))
        userService.allowResolve("FallbackUser", authenticatedUuid, User(userUUID))

        val result = successResult(entryId = "missing", userName = "FallbackUser", uuid = authenticatedUuid)
        val preparation = service.prepareCredentialForSuccessfulAuth(handler, result)

        assertNull(preparation.failureReason)
        assertEquals(listOf(ResolveRequest("FallbackUser", authenticatedUuid)), userService.canCreateCalls)
        assertTrue(userService.createCalls.isEmpty())

        val commit = service.commitPreparedAuth(handler, result, preparation)

        assertNull(commit.failureReason)
        assertEquals(listOf(ResolveRequest("FallbackUser", authenticatedUuid)), userService.createCalls)
        assertEquals(userUUID, commit.credentialToSubmit?.getBoundUserUUID())
    }

    @Test
    fun `prepare is read-only and findBoundProfileId does not create entries`() {
        val authenticatedUuid = UUID.fromString("77777777-7777-7777-7777-777777777777")
        val userUUID = UUID.fromString("88888888-8888-8888-8888-888888888888")
        val handler = RecordingHyperZonePlayer()
        val result = successResult(entryId = "mojang", userName = "BoundUser", uuid = authenticatedUuid)

        setConfigs(entryConfig("mojang", true))
        entryStore.records += EntryRecord("mojang", "BoundUser", authenticatedUuid, userUUID)
        userService.allowResolve("BoundUser", authenticatedUuid, User(userUUID))

        val found = service.findBoundProfileIdByAuthenticatedEntry(result)
        assertEquals(userUUID, found)
        assertEquals(listOf(EntryRecord("mojang", "BoundUser", authenticatedUuid, userUUID)), entryStore.records)

        val preparation = service.prepareCredentialForSuccessfulAuth(handler, result)
        assertNull(preparation.failureReason)
        assertEquals(userUUID, preparation.boundUserUUID)
        assertEquals(userUUID, preparation.credentialToSubmit?.getBoundUserUUID())
        assertTrue(userService.createCalls.isEmpty())
        assertEquals(1, entryStore.records.size)
    }

    @Test
    fun `create blocked keeps credential unbound so waiting area can guide rename or bindcode`() {
        val authenticatedUuid = UUID.fromString("99999999-9999-9999-9999-999999999999")
        val handler = RecordingHyperZonePlayer()
        val result = successResult(entryId = "mojang", userName = "BlockedUser", uuid = authenticatedUuid)

        setConfigs(entryConfig("mojang", true))

        val preparation = service.prepareCredentialForSuccessfulAuth(handler, result)
        assertNull(preparation.failureReason)
        assertFalse(preparation.createAllowed)

        val commit = service.commitPreparedAuth(handler, result, preparation)
        assertNull(commit.failureReason)
        assertNull(commit.credentialToSubmit?.getBoundUserUUID())
        assertTrue(userService.createCalls.isEmpty())
        assertTrue(entryStore.records.isEmpty())
    }

    @Test
    fun `credentials carry official and skin-site login method using entry name`() {
        val mojangUuid = UUID.fromString("55555555-5555-4555-8555-555555555555")
        val skinUuid = UUID.fromString("66666666-6666-4666-8666-666666666666")
        val mojangUserUUID = UUID.fromString("77777777-7777-4777-8777-777777777777")
        val skinUserUUID = UUID.fromString("88888888-8888-4888-8888-888888888888")
        val mojangHandler = RecordingHyperZonePlayer()
        val skinHandler = RecordingHyperZonePlayer()

        setConfigs(
            EntryConfig().apply {
                id = "mojang"
                name = "Mojang Official"
                yggdrasil = EntryConfig.YggdrasilAuthConfig().apply {
                    url = "https://sessionserver.mojang.com/session/minecraft/hasJoined?username={username}&serverId={serverId}"
                }
            },
            EntryConfig().apply {
                id = "littleskin"
                name = "Little Skin"
                yggdrasil = EntryConfig.YggdrasilAuthConfig().apply {
                    url = "https://littleskin.cn/api/yggdrasil/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}"
                }
            },
        )
        userService.allowResolve("Official", mojangUuid, User(mojangUserUUID))
        userService.allowResolve("SkinUser", skinUuid, User(skinUserUUID))

        val officialResult = successResult("mojang", "Official", mojangUuid)
        val officialPrep = service.prepareCredentialForSuccessfulAuth(mojangHandler, officialResult)
        val officialCredential = service.commitPreparedAuth(mojangHandler, officialResult, officialPrep).credentialToSubmit

        val skinResult = successResult("littleskin", "SkinUser", skinUuid)
        val skinPrep = service.prepareCredentialForSuccessfulAuth(skinHandler, skinResult)
        val skinCredential = service.commitPreparedAuth(skinHandler, skinResult, skinPrep).credentialToSubmit

        assertEquals(
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL, "Mojang Official"),
            officialCredential?.loginMethod,
        )
        assertEquals(
            HyperZoneLoginMethod(HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE, "Little Skin"),
            skinCredential?.loginMethod,
        )
    }

    private fun successResult(entryId: String, userName: String, uuid: UUID): YggdrasilAuthResult.Success {
        return YggdrasilAuthResult.Success(
            profile = GameProfile(uuid, userName, emptyList()),
            entryId = entryId,
            serverUrl = "https://sessionserver.example/hasJoined"
        )
    }

    private fun setConfigs(vararg configs: EntryConfig) {
        val field = EntryConfigManager::class.java.getDeclaredField("entryConfigs")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val entries = field.get(entryConfigManager) as MutableMap<String, EntryConfig>
        entries.clear()
        configs.forEach { entries[it.id] = it }
    }

    private fun entryConfig(id: String, passThroughUuid: Boolean): EntryConfig {
        return EntryConfig().apply {
            this.id = id
            this.name = id
            this.yggdrasil = EntryConfig.YggdrasilAuthConfig().apply {
                url = "https://sessionserver.example/hasJoined?username={username}&serverId={serverId}"
                passYggdrasilUuidToProfileResolve = passThroughUuid
            }
        }
    }

    private fun <T> interfaceStub(type: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Byte::class.javaPrimitiveType -> 0.toByte()
                Short::class.javaPrimitiveType -> 0.toShort()
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                Double::class.javaPrimitiveType -> 0.0
                Char::class.javaPrimitiveType -> 0.toChar()
                else -> null
            }
        } as T
    }

    private data class ResolveRequest(
        val userName: String,
        val uuid: UUID?
    )

    private class RecordingProfileService : HyperZoneUserService {
        private val allowedResolutions = mutableMapOf<ResolveRequest, User>()
        private val usersById = mutableMapOf<UUID, User>()
        val canCreateCalls = mutableListOf<ResolveRequest>()
        val createCalls = mutableListOf<ResolveRequest>()

        fun allowResolve(userName: String, uuid: UUID?, profile: User) {
            allowedResolutions[ResolveRequest(userName, uuid)] = profile
            usersById[profile.id] = profile
        }

        override fun getUser(userUUID: UUID): User? = usersById[userUUID]

        override fun getUserByName(name: String) = null

        override fun getUserByGameUuid(playerUuid: UUID): User? = null

        override fun getAttachedUser(player: HyperZonePlayer): User? = null

        override fun attachUser(player: HyperZonePlayer, userUUID: UUID): User? = null

        override fun canCreateUser(credential: HyperZoneCredential): Boolean {
            val request = ResolveRequest(
                credential.getRegistrationName() ?: error("No registration name"),
                credential.getSuggestedGameUuid()
            )
            canCreateCalls += request
            return allowedResolutions.containsKey(request)
        }

        override fun createUser(credential: HyperZoneCredential): User {
            val request = ResolveRequest(
                credential.getRegistrationName() ?: error("No registration name"),
                credential.getSuggestedGameUuid()
            )
            createCalls += request
            return allowedResolutions[request]
                ?: throw IllegalStateException("Unexpected resolve request: $request")
        }

        override fun resolveAuthenticatedUser(player: HyperZonePlayer): User? = null

        override fun bindSubmittedCredentials(player: HyperZonePlayer, userUUID: UUID): User {
            throw UnsupportedOperationException("Not used in this test")
        }
    }

    private class FakeEntryBindingStore : EntryBindingStore {
        val records = mutableListOf<EntryRecord>()

        override fun findEntriesByUuid(entryId: String, uuid: UUID): List<EntryRecord> {
            return records.filter { it.entryId.equals(entryId, ignoreCase = true) && it.uuid == uuid }
        }

        override fun findEntryByUuid(entryId: String, uuid: UUID): UUID? {
            return findEntriesByUuid(entryId, uuid).map { it.userUUID }.distinct().firstOrNull()
        }

        override fun createEntry(entryId: String, name: String, uuid: UUID, pid: UUID): Boolean {
            if (findEntriesByUuid(entryId, uuid).isNotEmpty()) {
                return false
            }
            records += EntryRecord(entryId.lowercase(), name, uuid, pid)
            return true
        }

        override fun deleteEntry(entryId: String, uuid: UUID, pid: UUID): Boolean {
            return records.removeIf {
                it.entryId.equals(entryId, ignoreCase = true) && it.uuid == uuid && it.userUUID == pid
            }
        }

        override fun updateEntryName(entryId: String, uuid: UUID, newName: String): Boolean {
            val matching = findEntriesByUuid(entryId, uuid)
            if (matching.isEmpty()) return false
            matching.forEach { record ->
                val index = records.indexOf(record)
                records[index] = record.copy(name = newName)
            }
            return true
        }

        override fun findEntriesByProfileId(entryId: String, userUUID: UUID): List<EntryRecord> {
            return records.filter {
                it.entryId.equals(entryId, ignoreCase = true) && it.userUUID == userUUID
            }
        }

        override fun findProfileIdsByUuid(entryIds: Collection<String>, uuid: UUID): Set<UUID> {
            val normalized = entryIds.map { it.lowercase() }.toSet()
            return records.filter { it.entryId in normalized && it.uuid == uuid }
                .mapTo(linkedSetOf()) { it.userUUID }
        }
    }

    private class RecordingHyperZonePlayer : HyperZonePlayer {
        override val loginIdentity = ClientLoginIdentity("Recording", UUID.randomUUID())
        override val userUUID: UUID? = null
        private val submittedCredentials = mutableListOf<HyperZoneCredential>()
        private val temporaryProfile: GameProfile = GameProfile(UUID.randomUUID(), "temp", emptyList())

        override val isOnlinePlayer: Boolean = false

        override fun hasAttachedUser(): Boolean = false

        override fun getSubmittedCredentials(): List<HyperZoneCredential> = submittedCredentials.toList()

        override fun canBind(): Boolean = true


        override fun resetVerify() = Unit

        override fun sendMessage(message: Component) = Unit

        override fun getTemporaryGameProfile(): GameProfile = temporaryProfile

        override fun getAttachedGameProfile(): GameProfile = temporaryProfile
    }
}
