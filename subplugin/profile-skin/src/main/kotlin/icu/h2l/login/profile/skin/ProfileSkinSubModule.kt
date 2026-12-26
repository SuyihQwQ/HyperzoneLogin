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

package icu.h2l.login.profile.skin

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.api.db.table.UserTable
import icu.h2l.api.log.info
import icu.h2l.api.log.warn
import icu.h2l.api.message.HyperZoneModuleMessageResources
import icu.h2l.api.module.HyperSubModule
import icu.h2l.api.profile.HyperZoneUserServiceProvider
import icu.h2l.api.profile.UserMergeHandler
import icu.h2l.api.profile.UserMergeHandlerRegistry
import icu.h2l.login.profile.skin.api.db.ProfileSkinCacheTable
import icu.h2l.login.profile.skin.api.db.ProfileSkinUserTable
import icu.h2l.login.profile.skin.config.ProfileSkinConfigLoader
import icu.h2l.login.profile.skin.config.ProfileSkinDebug
import icu.h2l.login.profile.skin.db.ProfileSkinCacheRepository
import icu.h2l.login.profile.skin.db.ProfileSkinCacheTableManager
import icu.h2l.login.profile.skin.db.ProfileSkinProfileRepository
import icu.h2l.login.profile.skin.net.MineSkinClient
import icu.h2l.login.profile.skin.service.ProfileSkinAuthenticatedListener
import icu.h2l.login.profile.skin.service.ProfileSkinBindingService
import icu.h2l.login.profile.skin.service.ProfileSkinRuntimeCache
import icu.h2l.login.profile.skin.service.ProfileSkinSelfReplayService
import icu.h2l.login.profile.skin.service.ProfileSkinService
import icu.h2l.login.profile.skin.service.ProfileSkinTextureLoader
import icu.h2l.login.profile.skin.service.ProfileSkinUpdateBroadcaster
import icu.h2l.login.profile.skin.service.NetEaseSkinChannelHandler
import java.util.*

class ProfileSkinSubModule : HyperSubModule {
    lateinit var tableManager: ProfileSkinCacheTableManager
    lateinit var cacheRepository: ProfileSkinCacheRepository
    lateinit var profileRepository: ProfileSkinProfileRepository
    lateinit var bindingService: ProfileSkinBindingService
    lateinit var runtimeCache: ProfileSkinRuntimeCache
    lateinit var authenticatedListener: ProfileSkinAuthenticatedListener
    lateinit var service: ProfileSkinService
    lateinit var selfReplayService: ProfileSkinSelfReplayService

    override fun register(api: HyperZoneApi) {
        val proxy = api.proxy
        val dataDirectory = api.dataDirectory
        val databaseManager: HyperZoneDatabaseManager = api.databaseManager
        HyperZoneModuleMessageResources.copyBundledLocales(dataDirectory, "profile-skin", javaClass.classLoader)
        val config = ProfileSkinConfigLoader.load(dataDirectory)
        ProfileSkinDebug.configure(config.debug)
        val cacheTable = ProfileSkinCacheTable(
            prefix = databaseManager.tablePrefix
        )
        val userTable = ProfileSkinUserTable(
            prefix = databaseManager.tablePrefix,
            userTable = UserTable(databaseManager.tablePrefix),
            cacheTable = cacheTable
        )

        tableManager = ProfileSkinCacheTableManager(databaseManager, cacheTable, userTable)
        cacheRepository = ProfileSkinCacheRepository(databaseManager, cacheTable)
        profileRepository = ProfileSkinProfileRepository(databaseManager, userTable)
        bindingService = ProfileSkinBindingService(profileRepository, cacheRepository)
        runtimeCache = ProfileSkinRuntimeCache(
            ProfileSkinTextureLoader { userUUID ->
                bindingService.findSkinId(userUUID)?.let { skinId ->
                    cacheRepository.findBySkinId(skinId)?.textures
                }
            }
        )
        UserMergeHandlerRegistry.register(object : UserMergeHandler {
            override val handlerId: String = "profile-skin"

            override fun migrateUserBindings(sourceUserUUID: UUID, targetUserUUID: UUID) {
                if (!bindingService.migrateUserBindings(sourceUserUUID, targetUserUUID)) {
                    throw IllegalStateException("皮肤绑定迁移失败")
                }
            }
        })
        authenticatedListener = ProfileSkinAuthenticatedListener(proxy)
        val updateBroadcaster = ProfileSkinUpdateBroadcaster(proxy, api.hyperZonePlayers, config = config)
        selfReplayService = ProfileSkinSelfReplayService(
            api.hyperZonePlayers,
            runtimeCache
        )
        service = ProfileSkinService(
            config,
            cacheRepository,
            bindingService,
            runtimeCache,
            MineSkinClient(config),
            HyperZoneUserServiceProvider.get(),
            api.hyperZonePlayers,
            updateBroadcaster,
            selfReplayService,
        )

        tableManager.createTable()
        cleanupOrphanCacheRows(config.cacheRetentionDays)

        proxy.eventManager.register(api, tableManager)
        proxy.eventManager.register(api, authenticatedListener)
        proxy.eventManager.register(api, service)
        proxy.eventManager.register(api, selfReplayService)
        runCatching {
            api.net.clientChannelHandlers.register(NetEaseSkinChannelHandler.HANDLER_NAME) { _ ->
                NetEaseSkinChannelHandler(service, api.hyperZonePlayers)
            }
        }.onFailure { throwable ->
            warn { "[ProfileSkinFlow] 注册 hzl:skin 通道失败（网易基岩皮肤桥不可用）: ${throwable.message}" }
        }
        proxy.eventManager.register(api, object {
            @Subscribe
            fun onShutdown(@Suppress("UNUSED_PARAMETER") event: ProxyShutdownEvent) {
                service.close()
                runtimeCache.close()
            }
        })

        info { "ProfileSkinSubModule 已加载，skin_cache / skin_profile、认证监听、皮肤修复与 self replay 监听器已注册" }
    }

    private fun cleanupOrphanCacheRows(retentionDays: Int) {
        runCatching {
            val deleted = bindingService.cleanupOrphanCacheRows(retentionDays)
            if (deleted > 0) {
                info { "已清理 $deleted 条孤儿皮肤缓存行（保留期 ${retentionDays} 天）" }
            }
        }.onFailure { throwable ->
            warn { "启动时清理孤儿皮肤缓存失败: ${throwable.message}" }
        }
    }
}
