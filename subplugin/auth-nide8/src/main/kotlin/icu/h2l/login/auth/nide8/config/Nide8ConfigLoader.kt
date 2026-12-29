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

package icu.h2l.login.auth.nide8.config

import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.util.ConfigLoader
import java.nio.file.Path

/**
 * auth-nide8 模块级配置加载器。
 *
 * 配置加载后注册到 [HZLConfigRegistry]，读取处通过 [getConfig] 获取最新值，
 * 从而支持 `/hzl reload`（核心刷新注册表）与 `/hzl config regenerate`。
 */
object Nide8ConfigLoader {
    const val FILE_NAME = "auth-nide8.toml"
    const val REGISTRY_NAME = "auth-nide8"

    @Volatile
    private var config: Nide8ModuleConfig = Nide8ModuleConfig()

    @Volatile
    private var configAccess: HZLConfig<Nide8ModuleConfig>? = null

    fun load(dataDirectory: Path): Nide8ModuleConfig {
        val loaded = ConfigLoader.loadConfig(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { Nide8ModuleConfig() }
        )
        val access = object : HZLConfig<Nide8ModuleConfig>(
            dataDirectory,
            FILE_NAME,
            { Nide8ModuleConfig() },
        ) {}
        access.reload()
        configAccess = access
        HZLConfigRegistry.register(REGISTRY_NAME, access)
        config = loaded
        Nide8Debug.configure(loaded.debug)
        return loaded
    }

    /**
     * 读取当前生效的模块配置；已注册访问器时从注册表缓存读取最新值。
     */
    fun getConfig(): Nide8ModuleConfig {
        val access = configAccess ?: return config
        val latest = Nide8ModuleConfig().apply {
            (access.get("config.nide8.debug") as? Boolean)?.let { debug = it }
            parseLinkGroups(access.get("config.nide8.link-groups"))?.let { linkGroups = it }
            (access.get("config.nide8.first-batch-fallback") as? Boolean)?.let { firstBatchFallback = it }
            (access.get("config.nide8.total-timeout") as? Int)?.let { totalTimeoutMillis = it }
        }
        Nide8Debug.configure(latest.debug)
        return latest
    }

    /**
     * 重新从磁盘加载模块配置并返回最新值。
     */
    fun reload(): Nide8ModuleConfig {
        configAccess?.reload()
        return getConfig()
    }

    private fun parseLinkGroups(raw: Any?): MutableMap<String, MutableList<String>>? {
        val map = raw as? Map<*, *> ?: return null
        val result = linkedMapOf<String, MutableList<String>>()
        map.forEach { (keyValue, listValue) ->
            val key = keyValue?.toString() ?: return@forEach
            val entries = (listValue as? Iterable<*>)
                ?.mapNotNull { it?.toString() }
                ?.toMutableList()
                ?: mutableListOf()
            result[key] = entries
        }
        return result
    }
}
