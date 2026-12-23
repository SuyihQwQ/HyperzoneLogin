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

package icu.h2l.login.floodgate.gn

import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.HyperZoneApiProvider
import icu.h2l.api.config.HZLConfigRegistry

/**
 * 独立分发的 Floodgate GeyserNetease 模块入口。
 */
class FloodgateGnPlugin(
    private val server: ProxyServer,
) {
    private val logger = java.util.logging.Logger.getLogger("hzl-floodgate-gn")

    fun onEnable(@Suppress("UNUSED_PARAMETER") event: ProxyInitializeEvent) {
        if (server.pluginManager.getPlugin("hyperzonelogin").isEmpty) {
            logger.warning("HyperZoneLogin main plugin not found; Floodgate GN module will wait until available.")
            return
        }
        if (server.pluginManager.getPlugin("floodgate").isEmpty) {
            logger.info("Floodgate plugin not found; Floodgate GN module will stay inactive.")
            return
        }
        val enabledByCore = HZLConfigRegistry.get("core")?.get("config.modules.floodgate-gn") as? Boolean ?: true
        if (!enabledByCore) {
            logger.info("Floodgate GN module is disabled by core.toml modules.floodgate-gn=false.")
            return
        }
        val api = HyperZoneApiProvider.getOrNull()
        if (api == null) {
            logger.warning("HyperZoneLogin API is not ready; Floodgate GN module will not start.")
            return
        }
        try {
            api.registerModule(FloodgateGnSubModule())
        } catch (throwable: Throwable) {
            logger.warning("Failed to register FloodgateGnSubModule: ${throwable.message}")
        }
    }
}
