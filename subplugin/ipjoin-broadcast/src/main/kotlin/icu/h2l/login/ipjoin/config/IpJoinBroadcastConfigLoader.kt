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

package icu.h2l.login.ipjoin.config

import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.util.ConfigLoader
import java.nio.file.Path

/**
 * ipjoin-broadcast 模块配置加载器。
 *
 * 配置加载后注册到 [HZLConfigRegistry]，`/hzl reload` 会刷新注册表并回调
 * [registerAccess] 的 `onReload`，用于更新运行时配置快照与清空归属地缓存。
 */
object IpJoinBroadcastConfigLoader {
    const val FILE_NAME = "ipjoin-broadcast.toml"
    const val REGISTRY_NAME = "ipjoin-broadcast"

    @Volatile
    private var current: IpJoinBroadcastConfig = IpJoinBroadcastConfig()

    fun load(dataDirectory: Path): IpJoinBroadcastConfig {
        val loaded = ConfigLoader.loadConfig(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { IpJoinBroadcastConfig() },
        )
        current = loaded
        return loaded
    }

    fun getConfig(): IpJoinBroadcastConfig = current

    fun registerAccess(
        dataDirectory: Path,
        onReload: (IpJoinBroadcastConfig) -> Unit = {},
    ): HZLConfig<IpJoinBroadcastConfig> {
        load(dataDirectory)
        val access = object : HZLConfig<IpJoinBroadcastConfig>(
            dataDirectory,
            FILE_NAME,
            { IpJoinBroadcastConfig() },
        ) {
            override fun reload() {
                super.reload()
                onReload(load(dataDirectory))
            }
        }
        HZLConfigRegistry.register(REGISTRY_NAME, access)
        access.reload()
        return access
    }
}
