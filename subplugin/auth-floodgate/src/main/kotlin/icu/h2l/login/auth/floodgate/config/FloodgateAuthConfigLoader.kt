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

package icu.h2l.login.auth.floodgate.config

import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.util.ConfigLoader
import java.nio.file.Path

/**
 * `auth-floodgate.toml` 的加载与热重载入口。
 *
 * 加载后注册到 [HZLConfigRegistry]，读取处通过 [getConfig] 获取最新值，
 * 从而支持 `/hzl reload` 与 `/hzl config regenerate`。
 */
object FloodgateAuthConfigLoader {
    const val FILE_NAME = "auth-floodgate.toml"
    const val REGISTRY_NAME = "auth-floodgate"

    @Volatile
    private var config: FloodgateAuthConfig = FloodgateAuthConfig()

    @Volatile
    private var configAccess: HZLConfig<FloodgateAuthConfig>? = null

    fun load(dataDirectory: Path): FloodgateAuthConfig {
        val loaded = ConfigLoader.loadConfig(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { FloodgateAuthConfig() }
        )
        val access = object : HZLConfig<FloodgateAuthConfig>(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { FloodgateAuthConfig() },
        ) {}
        access.reload()
        configAccess = access
        HZLConfigRegistry.register(REGISTRY_NAME, access)
        config = loaded
        FloodgateDebug.configure(loaded.debug)
        return loaded
    }

    /**
     * 读取当前生效配置；已注册访问器时从注册表缓存读取最新值。
     */
    fun getConfig(): FloodgateAuthConfig {
        val access = configAccess ?: return config
        val latest = FloodgateAuthConfig().apply {
            (access.get("config.floodgate.strip-prefix") as? Boolean)?.let { stripUsernamePrefix = it }
            (access.get("config.floodgate.pass-uuid") as? Boolean)?.let { passFloodgateUuidToProfileResolve = it }
            (access.get("config.floodgate.auto-bind-linked-uuid") as? Boolean)?.let { autoBindLinkedUuid = it }
            (access.get("config.floodgate.debug") as? Boolean)?.let { debug = it }
            backendAttemptList = FloodgateAuthConfig.BackendAttemptListConfig().apply {
                enabled = (access.get("config.floodgate.backend-attempt-list.enabled") as? Boolean) ?: false
                servers = ((access.get("config.floodgate.backend-attempt-list.servers") as? Iterable<*>)
                    ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                    ?.toMutableList()) ?: mutableListOf()
            }
        }
        FloodgateDebug.configure(latest.debug)
        return latest
    }
}
