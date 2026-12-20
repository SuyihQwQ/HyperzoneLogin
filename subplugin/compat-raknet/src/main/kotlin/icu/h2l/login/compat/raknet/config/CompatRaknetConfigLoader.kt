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

package icu.h2l.login.compat.raknet.config

import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.util.ConfigLoader
import java.nio.file.Path

object CompatRaknetConfigLoader {
    const val FILE_NAME = "compat-raknet.toml"
    const val REGISTRY_NAME = "compat-raknet"

    fun load(dataDirectory: Path): CompatRaknetConfig {
        return ConfigLoader.loadConfig(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { CompatRaknetConfig() },
        )
    }

    fun registerAccess(
        dataDirectory: Path,
        onReload: (HZLConfig<CompatRaknetConfig>) -> Unit = {},
    ): HZLConfig<CompatRaknetConfig> {
        // 先确保配置文件与注释已生成，再注册跨模块访问器供 /hzl reload 刷新缓存。
        load(dataDirectory)
        val access = object : HZLConfig<CompatRaknetConfig>(
            dataDirectory,
            FILE_NAME,
            { CompatRaknetConfig() },
        ) {
            override fun reload() {
                super.reload()
                onReload(this)
            }
        }
        HZLConfigRegistry.register(REGISTRY_NAME, access)
        return access
    }
}
