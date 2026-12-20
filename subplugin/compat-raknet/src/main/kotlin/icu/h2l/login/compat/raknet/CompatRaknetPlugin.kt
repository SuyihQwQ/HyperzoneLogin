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

package icu.h2l.login.compat.raknet

import com.google.inject.Inject
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.plugin.Plugin
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.HyperZoneApiProvider
import icu.h2l.api.config.HZLConfigRegistry

@Plugin(id = "hzl-compat-raknet", name = "HyperZoneLogin - Compat RakNet")
class CompatRaknetPlugin @Inject constructor(
    private val server: ProxyServer,
) {
    private val logger = java.util.logging.Logger.getLogger("hzl-compat-raknet")

    /**
     * 由 [CompatRaknetBootstrap] 在 `ProxyInitializeEvent` 的 [com.velocitypowered.api.event.PostOrder.LAST]
     * 回调中调用，确保主插件已完成 `onEnable`（包括客户端 channel handler 注册器初始化）。
     */
    fun onEnable(@Suppress("UNUSED_PARAMETER") event: ProxyInitializeEvent) {
        if (server.pluginManager.getPlugin("hyperzonelogin").isEmpty) {
            logger.warning("HyperZoneLogin main plugin not found; Compat RakNet module will wait until available.")
            return
        }
        if (server.pluginManager.getPlugin("raknetify").isEmpty) {
            logger.info("Raknetify2 plugin not found; Compat RakNet module will stay inactive.")
            return
        }
        val coreConfig = HZLConfigRegistry.get("core")
        val enabledByCore = coreConfig?.get("config.modules.compat-raknet") as? Boolean ?: true
        if (!enabledByCore) {
            logger.info("Compat RakNet module is disabled by core.toml modules.compat-raknet=false.")
            return
        }

        val api = HyperZoneApiProvider.getOrNull()
        if (api == null) {
            logger.warning("HyperZoneLogin API is not ready; Compat RakNet module will not start.")
            return
        }
        try {
            api.registerModule(CompatRaknetSubModule())
        } catch (throwable: Throwable) {
            logger.warning("Failed to register CompatRaknetSubModule: ${throwable.message}")
        }
    }
}
