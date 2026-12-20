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

package icu.h2l.login.auth.online.config

import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.util.ConfigLoader
import java.nio.file.Path

/**
 * auth-yggd 模块级配置加载器。
 *
 * 配置加载后注册到 [HZLConfigRegistry]，读取处通过 [getConfig] 获取最新值，
 * 从而支持 `/hzl reload`（核心刷新注册表）与 `/hzl config regenerate`。
 */
object YggdrasilConfigLoader {
    const val FILE_NAME = "auth-yggd.toml"
    const val REGISTRY_NAME = "auth-yggd"

    @Volatile
    private var config: YggdrasilModuleConfig = YggdrasilModuleConfig()

    @Volatile
    private var configAccess: HZLConfig<YggdrasilModuleConfig>? = null

    fun load(dataDirectory: Path): YggdrasilModuleConfig {
        val loaded = ConfigLoader.loadConfig(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { YggdrasilModuleConfig() }
        )
        val access = object : HZLConfig<YggdrasilModuleConfig>(
            dataDirectory,
            FILE_NAME,
            { YggdrasilModuleConfig() },
        ) {}
        access.reload()
        configAccess = access
        HZLConfigRegistry.register(REGISTRY_NAME, access)
        config = loaded
        YggdrasilDebug.configure(loaded.debug)
        return loaded
    }

    /**
     * 读取当前生效的模块配置；已注册访问器时从注册表缓存读取最新值。
     */
    fun getConfig(): YggdrasilModuleConfig {
        val access = configAccess ?: return config
        val latest = YggdrasilModuleConfig().apply {
            (access.get("config.yggdrasil.debug") as? Boolean)?.let { debug = it }
            parseLinkGroups(access.get("config.yggdrasil.link-groups"))?.let { linkGroups = it }
            (access.get("config.yggdrasil.first-batch-fallback") as? Boolean)?.let { firstBatchFallback = it }
            (access.get("config.yggdrasil.total-timeout") as? Int)?.let { totalTimeoutMillis = it }
        }
        YggdrasilDebug.configure(latest.debug)
        return latest
    }

    /**
     * 重新从磁盘加载模块配置并返回最新值。
     */
    fun reload(): YggdrasilModuleConfig {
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
