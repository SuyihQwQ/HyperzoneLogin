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

package icu.h2l.login.auth.offline.config

import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.util.ConfigLoader
import java.nio.file.Files
import java.nio.file.Path

/**
 * `auth-offline.toml` 的加载、缓存与热重载入口。
 *
 * - 配置对象在每次读取时校验磁盘文件指纹（内容哈希 + 大小）；文件被外部修改后，
 *   [getConfig] 会自动重新解析并返回最新配置，无需重启或手动调用 `/hzl reload`。
 * - 同时把配置以 [REGISTRY_NAME] 注册到 [HZLConfigRegistry]，供 `/hzl reload`
 *   （`reloadAll`）与 `/hzl config regenerate`（`regenerateAll`）统一处理。
 */
object AuthOfflineConfigLoader {
    const val FILE_NAME = "auth-offline.toml"
    const val REGISTRY_NAME = "auth-offline"

    private data class FileFingerprint(
        val contentHash: Int,
        val contentSize: Long,
    )

    private data class LoadedConfig(
        val dataDirectory: Path,
        val config: AuthOfflineConfig,
        val fingerprint: FileFingerprint,
    )

    @Volatile
    private var loaded: LoadedConfig? = null

    @Volatile
    private var configAccess: HZLConfig<AuthOfflineConfig>? = null

    /**
     * 从数据目录加载配置（首次加载会生成默认文件），并注册 [HZLConfig] 访问器。
     */
    fun load(dataDirectory: Path): AuthOfflineConfig {
        val config = loadFromDisk(dataDirectory)
        loaded = LoadedConfig(
            dataDirectory = dataDirectory,
            config = config,
            fingerprint = fingerprint(dataDirectory),
        )
        registerConfigAccess(dataDirectory)
        return config
    }

    /**
     * 获取最新配置；若磁盘文件自上次加载后发生变化会自动重新加载。
     */
    fun getConfig(): AuthOfflineConfig {
        val current = loaded ?: error("AuthOfflineConfigLoader.load() must be called before getConfig()")
        if (isFileChanged(current)) {
            return reload()
        }
        return current.config
    }

    /**
     * 强制从磁盘重新读取配置并刷新缓存。
     */
    fun reload(): AuthOfflineConfig {
        val current = loaded ?: error("AuthOfflineConfigLoader.load() must be called before reload()")
        val config = loadFromDisk(current.dataDirectory)
        loaded = LoadedConfig(
            dataDirectory = current.dataDirectory,
            config = config,
            fingerprint = fingerprint(current.dataDirectory),
        )
        return config
    }

    /**
     * 已注册到 [HZLConfigRegistry] 的配置访问器（未加载前为 null）。
     */
    fun configAccess(): HZLConfig<AuthOfflineConfig>? = configAccess

    private fun loadFromDisk(dataDirectory: Path): AuthOfflineConfig {
        return ConfigLoader.loadConfig(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            nodePath = emptyArray(),
            defaultProvider = { AuthOfflineConfig() }
        )
    }

    private fun registerConfigAccess(dataDirectory: Path) {
        val access = object : HZLConfig<AuthOfflineConfig>(
            dataDirectory = dataDirectory,
            fileName = FILE_NAME,
            defaultProvider = { AuthOfflineConfig() }
        ) {}
        access.reload()
        configAccess = access
        HZLConfigRegistry.register(REGISTRY_NAME, access)
    }

    private fun isFileChanged(current: LoadedConfig): Boolean {
        val path = current.dataDirectory.resolve(FILE_NAME)
        if (Files.notExists(path)) {
            return true
        }
        return fingerprint(current.dataDirectory) != current.fingerprint
    }

    private fun fingerprint(dataDirectory: Path): FileFingerprint {
        return runCatching {
            val bytes = Files.readAllBytes(dataDirectory.resolve(FILE_NAME))
            FileFingerprint(bytes.contentHashCode(), bytes.size.toLong())
        }.getOrDefault(FileFingerprint(MISSING_FILE_HASH, MISSING_FILE_SIZE))
    }

    private const val MISSING_FILE_HASH = Int.MIN_VALUE
    private const val MISSING_FILE_SIZE = -1L
}
