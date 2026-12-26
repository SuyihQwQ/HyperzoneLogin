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

package icu.h2l.login.auth.offline

import icu.h2l.api.HyperZoneApi
import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.api.db.table.UserTable
import icu.h2l.api.log.info
import icu.h2l.api.message.HyperZoneModuleMessageResources
import icu.h2l.api.module.HyperSubModule
import icu.h2l.api.player.BackendAttemptListOverrideRegistry
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.profile.HyperZoneUserServiceProvider
import icu.h2l.api.profile.ProfileRegistrationMethodResolution
import icu.h2l.api.profile.ProfileRegistrationMethodResolverRegistry
import icu.h2l.api.profile.UserMergeHandler
import icu.h2l.api.profile.UserMergeHandlerRegistry
import icu.h2l.login.auth.offline.command.OfflineAuthCommandRegistrar
import icu.h2l.login.auth.offline.config.AuthOfflineConfigLoader
import icu.h2l.login.auth.offline.db.OfflineAuthRepository
import icu.h2l.login.auth.offline.db.OfflineAuthTableManager
import icu.h2l.login.auth.offline.listener.OfflineLoginIdentityResolveListener
import icu.h2l.login.auth.offline.listener.OfflinePreLoginListener
import icu.h2l.login.auth.offline.listener.OfflineSessionAuthListener
import icu.h2l.login.auth.offline.mail.OfflineAuthEmailSender
import icu.h2l.login.auth.offline.mail.ReloadingOfflineAuthEmailSender
import icu.h2l.login.auth.offline.service.OfflineAuthService
import icu.h2l.login.auth.offline.service.PendingOfflineRegistrationManager
import icu.h2l.login.auth.offline.totp.OfflineTotpAuthenticator
import icu.h2l.login.auth.offline.util.ExtraUuidUtils
import icu.h2l.login.auth.offline.util.uuid.PCL2UUIDUtil
import java.util.UUID

class OfflineSubModule : HyperSubModule {
    lateinit var offlineAuthTableManager: OfflineAuthTableManager
    lateinit var offlineAuthRepository: OfflineAuthRepository
    lateinit var offlineAuthService: OfflineAuthService

    override fun register(api: HyperZoneApi) {
        api.credentialChannelRegistry.registerChannel("offline")

        val proxy = api.proxy
        val dataDirectory = api.dataDirectory
        val databaseManager: HyperZoneDatabaseManager = api.databaseManager

        val userTable = UserTable(databaseManager.tablePrefix)
        HyperZoneModuleMessageResources.copyBundledLocales(dataDirectory, "auth-offline", javaClass.classLoader)
        // Load offline matching configuration for this module
        AuthOfflineConfigLoader.load(dataDirectory)
        BackendAttemptListOverrideRegistry.registerProvider("offline") {
            val cfg = AuthOfflineConfigLoader.getConfig().backendAttemptList
            BackendAttemptListOverrideRegistry.Rule(cfg.enabled, cfg.servers)
        }
        offlineAuthTableManager = OfflineAuthTableManager(
            databaseManager = databaseManager,
            tablePrefix = databaseManager.tablePrefix,
            userTable = userTable
        )
        offlineAuthRepository = OfflineAuthRepository(
            databaseManager = databaseManager,
            table = offlineAuthTableManager.offlineAuthTable
        )
        ProfileRegistrationMethodResolverRegistry.register(priority = 10) { user, activeProfile ->
            val entry = offlineAuthRepository.getByProfileId(user.id) ?: return@register null
            val activeUuid = activeProfile?.uuid ?: return@register null
            val matchesOfflineUuid = activeUuid == ExtraUuidUtils.getNormalOfflineUUID(entry.name) ||
                runCatching { PCL2UUIDUtil.isPCL2UUID(activeUuid, entry.name) }.getOrDefault(false)
            if (!matchesOfflineUuid) return@register null
            ProfileRegistrationMethodResolution(
                loginMethod = HyperZoneLoginMethod(HyperZoneLoginMethodKind.OFFLINE),
                attemptListKey = "offline",
            )
        }
        UserMergeHandlerRegistry.register(object : UserMergeHandler {
            override val handlerId: String = "auth-offline"

            override fun migrateUserBindings(sourceUserUUID: UUID, targetUserUUID: UUID) {
                if (!offlineAuthRepository.migrateUserBindings(sourceUserUUID, targetUserUUID)) {
                    throw IllegalStateException(OfflineAuthMessages.MERGE_MIGRATE_FAILED)
                }
            }
        })
        val logger = java.util.logging.Logger.getLogger("hzl-auth-offline")
        val emailSender: OfflineAuthEmailSender = ReloadingOfflineAuthEmailSender(
            logger = logger,
            emailConfigProvider = { AuthOfflineConfigLoader.getConfig().main.email },
        )
        val totpAuthenticator = OfflineTotpAuthenticator(
            issuerProvider = { AuthOfflineConfigLoader.getConfig().main.totp.issuer },
            pendingExpireMinutesProvider = { AuthOfflineConfigLoader.getConfig().main.totp.pendingExpireMinutes },
        )
        val pendingRegistrations = PendingOfflineRegistrationManager()
        offlineAuthService = OfflineAuthService(
            repository = offlineAuthRepository,
            pendingRegistrations = pendingRegistrations,
            playerAccessor = api.hyperZonePlayers,
            userService = HyperZoneUserServiceProvider.get(),
            emailSender = emailSender,
            totpAuthenticator = totpAuthenticator,
            proxy = proxy
        )
        offlineAuthTableManager.createTable()
        proxy.eventManager.register(api, offlineAuthTableManager)

        // Register pre-login listener (handles channel init + offline UUID matching)
        proxy.eventManager.register(api, OfflinePreLoginListener())
        proxy.eventManager.register(api, OfflineSessionAuthListener(offlineAuthService))
        proxy.eventManager.register(
            api,
            OfflineProfileLookupListener(
                repository = offlineAuthRepository,
                userService = HyperZoneUserServiceProvider.get(),
            )
        )
        proxy.eventManager.register(
            api,
            OfflineLoginIdentityResolveListener(
                repository = offlineAuthRepository,
                userService = HyperZoneUserServiceProvider.get(),
            )
        )

        OfflineAuthCommandRegistrar.registerAll(
            commandManager = api.chatCommandManager,
            authService = offlineAuthService
        )
        proxy.eventManager.register(api, OfflineWaitingAreaEventListener(offlineAuthService))
        info { "OfflineSubModule 已加载，离线聊天命令与提示监听器已注册" }
    }
}
