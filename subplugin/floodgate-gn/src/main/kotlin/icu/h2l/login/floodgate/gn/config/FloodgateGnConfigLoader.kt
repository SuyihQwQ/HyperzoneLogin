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

package icu.h2l.login.floodgate.gn.config

import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.util.ConfigLoader
import java.nio.file.Path

/**
 * `floodgate-gn.toml` 的加载与热重载入口。
 */
object FloodgateGnConfigLoader {
    const val FILE_NAME = "floodgate-gn.toml"
    const val REGISTRY_NAME = "floodgate-gn"

    @Volatile
    private var config: FloodgateGnConfig = FloodgateGnConfig()

    @Volatile
    private var configAccess: HZLConfig<FloodgateGnConfig>? = null

    fun load(dataDirectory: Path): FloodgateGnConfig {
        val loaded = ConfigLoader.loadConfig(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { FloodgateGnConfig() },
        )
        val access = object : HZLConfig<FloodgateGnConfig>(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { FloodgateGnConfig() },
        ) {}
        access.reload()
        configAccess = access
        HZLConfigRegistry.register(REGISTRY_NAME, access)
        config = loaded
        return loaded
    }

    fun getConfig(): FloodgateGnConfig {
        val access = configAccess ?: return config
        return FloodgateGnConfig().apply {
            backendAttemptList = FloodgateGnConfig.BackendAttemptListConfig().apply {
                enabled = (access.get("config.floodgate-gn.backend-attempt-list.enabled") as? Boolean) ?: false
                servers = ((access.get("config.floodgate-gn.backend-attempt-list.servers") as? Iterable<*>)
                    ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                    ?.toMutableList()) ?: mutableListOf()
            }
        }
    }
}
