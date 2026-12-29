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

package icu.h2l.login.auth.nide8.main

import icu.h2l.api.HyperZoneApi
import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.api.db.table.UserTable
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
import icu.h2l.login.auth.nide8.config.Nide8ConfigLoader
import icu.h2l.login.auth.nide8.config.Nide8Debug
import icu.h2l.login.auth.nide8.db.EntryDatabaseHelper
import icu.h2l.login.auth.nide8.db.EntryTableManager
import icu.h2l.login.auth.nide8.listener.AuthListener
import icu.h2l.login.auth.nide8.listener.Nide8ProfileLookupListener
import icu.h2l.login.auth.nide8.manager.EntryConfigManager
import icu.h2l.login.auth.nide8.manager.Nide8AuthModule
import icu.h2l.login.auth.nide8.util.ChannelIdUtil
import java.util.*

class Nide8SubModule : HyperSubModule {
    lateinit var entryConfigManager: EntryConfigManager
    lateinit var entryTableManager: EntryTableManager
    lateinit var nide8AuthModule: Nide8AuthModule

    override fun register(api: HyperZoneApi) {
        val proxy = api.proxy
        val dataDirectory = api.dataDirectory
        val databaseManager: HyperZoneDatabaseManager = api.databaseManager
        HyperZoneModuleMessageResources.copyBundledLocales(dataDirectory, "auth-nide8", javaClass.classLoader)

        val moduleConfig = Nide8ConfigLoader.load(dataDirectory)
        Nide8Debug.configure(moduleConfig.debug)

        val entryConfigManager = EntryConfigManager(dataDirectory, proxy)
        val entryTableManager = EntryTableManager(
            databaseManager = databaseManager,
            tablePrefix = databaseManager.tablePrefix,
            userTable = UserTable(databaseManager.tablePrefix)
        )

        proxy.eventManager.register(api, entryTableManager)

        entryConfigManager.loadAllConfigs()

        entryConfigManager.getAllConfigs().forEach { (_, entry) ->
            api.credentialChannelRegistry.registerChannel(ChannelIdUtil.getChannelId(entry.id))
            val key = ChannelIdUtil.getChannelId(entry.id).lowercase()
            BackendAttemptListOverrideRegistry.registerProvider(key) {
                val cfg = entryConfigManager.getConfigById(entry.id)?.backendAttemptList
                if (cfg == null) null else BackendAttemptListOverrideRegistry.Rule(cfg.enabled, cfg.servers)
            }
        }

        val userService = HyperZoneUserServiceProvider.get()
        val entryDatabaseHelper = EntryDatabaseHelper(
            databaseManager = databaseManager,
            entryTableManager = entryTableManager,
        )
        ProfileRegistrationMethodResolverRegistry.register(priority = 100) { user, activeProfile ->
            val activeUuid = activeProfile?.uuid
            if (activeUuid == null) return@register null
            val matched = entryConfigManager.getAllConfigs().values.firstOrNull { entry ->
                entryDatabaseHelper.findEntriesByProfileId(entry.id, user.id).any { it.uuid == activeUuid }
            } ?: return@register null
            val method = HyperZoneLoginMethod(
                kind = HyperZoneLoginMethodKind.NIDE8,
                detail = matched.name,
            )
            ProfileRegistrationMethodResolution(
                loginMethod = method,
                attemptListKey = ChannelIdUtil.getChannelId(matched.id).lowercase(),
            )
        }
        UserMergeHandlerRegistry.register(object : UserMergeHandler {
            override val handlerId: String = "auth-nide8"

            override fun migrateUserBindings(sourceUserUUID: UUID, targetUserUUID: UUID) {
                if (!entryDatabaseHelper.migrateUserBindings(sourceUserUUID, targetUserUUID)) {
                    throw IllegalStateException("Nide8 入口绑定迁移失败")
                }
            }
        })

        val nide8AuthModule = Nide8AuthModule(
            proxy = proxy,
            entryConfigManager = entryConfigManager,
            databaseManager = databaseManager,
            entryTableManager = entryTableManager,
            entryDatabaseHelper = entryDatabaseHelper,
            userService = userService,
            playerAccessor = api.hyperZonePlayers
        )
        val authListener = AuthListener(nide8AuthModule)

        proxy.eventManager.register(api, authListener)
        proxy.eventManager.register(
            api,
            Nide8ProfileLookupListener(
                entryConfigManager = entryConfigManager,
                entryDatabaseHelper = entryDatabaseHelper,
                userService = userService,
            )
        )

        this.entryConfigManager = entryConfigManager
        this.entryTableManager = entryTableManager
        this.nide8AuthModule = nide8AuthModule

    }

    private fun isOfficialEntry(entryId: String, entry: icu.h2l.login.auth.nide8.config.EntryConfig): Boolean {
        if (entryId.equals("mojang", ignoreCase = true)) return true
        val url = entry.nide8.resolvedUrl
        val host = Regex("^https?://([^/]+)").find(url)?.groupValues?.getOrNull(1) ?: return false
        return host.equals("sessionserver.mojang.com", ignoreCase = true) ||
            host.endsWith(".mojang.com", ignoreCase = true)
    }
}
