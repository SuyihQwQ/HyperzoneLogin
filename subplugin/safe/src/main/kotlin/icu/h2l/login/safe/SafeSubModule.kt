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

package icu.h2l.login.safe

import icu.h2l.api.HyperZoneApi
import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.log.info
import icu.h2l.api.message.HyperZoneModuleMessageResources
import icu.h2l.api.module.HyperSubModule
import icu.h2l.login.safe.config.HZLConfigSafeSettingsProvider
import icu.h2l.login.safe.config.SafeConfig
import icu.h2l.login.safe.config.SafeConfigLoader
import icu.h2l.login.safe.listener.AuthFailureGuardListener
import icu.h2l.login.safe.listener.BypassGuardListener
import icu.h2l.login.safe.listener.PreLoginGuardListener
import icu.h2l.login.safe.service.ConnectionRateLimiter
import icu.h2l.login.safe.service.EntryGuard
import icu.h2l.login.safe.service.GuardedChannels
import icu.h2l.login.safe.service.IpCooldownManager
import icu.h2l.login.safe.service.IpConcurrentOnlineGuard
import icu.h2l.login.safe.service.StrictModeController
import icu.h2l.login.safe.service.UsernameValidator

class SafeSubModule : HyperSubModule {
    override fun register(api: HyperZoneApi) {
        HyperZoneModuleMessageResources.copyBundledLocales(api.dataDirectory, "safe", javaClass.classLoader)
        // 先通过统一 ConfigLoader 创建/补齐 safe.toml（含注释翻译），再注册 HZLConfig 供热重载读取。
        SafeConfigLoader.load(api.dataDirectory)
        val configAccess = object : HZLConfig<SafeConfig>(
            api.dataDirectory,
            "safe.toml",
            { SafeConfig() },
        ) {}
        configAccess.reload()
        HZLConfigRegistry.register("safe", configAccess)

        val settings = HZLConfigSafeSettingsProvider(configAccess)
        val logger = java.util.logging.Logger.getLogger("hzl-safe")

        val globalRateLimiter = ConnectionRateLimiter(
            settings = { settings.current().globalRateLimit },
            protectedKeys = setOf(ConnectionRateLimiter.GLOBAL_KEY),
        )
        val ipRateLimiter = ConnectionRateLimiter(
            settings = { settings.current().ipRateLimit },
        )
        val strictGlobalRateLimiter = ConnectionRateLimiter(
            settings = { settings.current().strictGlobalRateLimit },
            protectedKeys = setOf(ConnectionRateLimiter.GLOBAL_KEY),
        )
        val strictIpRateLimiter = ConnectionRateLimiter(
            settings = { settings.current().strictIpRateLimit },
        )
        val ipCooldownManager = IpCooldownManager(
            settings = { settings.current().ipCooldown },
        )
        val authFailureCooldownManager = IpCooldownManager(
            settings = { settings.current().authFailure },
        )
        val strictModeController = StrictModeController(
            settings = { settings.current().strictMode },
            logger = logger,
        )
        val usernameValidator = UsernameValidator(
            settings = { settings.current().username },
        )
        val ipConcurrentGuard = IpConcurrentOnlineGuard(
            settings = { settings.current().ipLimit },
        )
        val guardedChannels = GuardedChannels()
        val entryGuard = EntryGuard(
            settings = settings,
            globalRateLimiter = globalRateLimiter,
            ipRateLimiter = ipRateLimiter,
            strictGlobalRateLimiter = strictGlobalRateLimiter,
            strictIpRateLimiter = strictIpRateLimiter,
            ipCooldownManager = ipCooldownManager,
            authFailureCooldownManager = authFailureCooldownManager,
            strictModeController = strictModeController,
            usernameValidator = usernameValidator,
            ipConcurrentGuard = ipConcurrentGuard,
            logger = logger,
        )

        api.proxy.eventManager.register(api, PreLoginGuardListener(entryGuard, guardedChannels, ipConcurrentGuard))
        api.proxy.eventManager.register(api, AuthFailureGuardListener(authFailureCooldownManager, logger))
        api.proxy.eventManager.register(
            api,
            BypassGuardListener(
                playerAccessor = api.hyperZonePlayers,
                guardedChannels = guardedChannels,
                entryGuard = entryGuard,
                settings = settings,
                ipConcurrentGuard = ipConcurrentGuard,
            ),
        )
        info { "SafeSubModule 已加载，入口层安全防护已启用（支持配置热重载与 Floodgate/在线模式兜底防护）" }
    }
}
