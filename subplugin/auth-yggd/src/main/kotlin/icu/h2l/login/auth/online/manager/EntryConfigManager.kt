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

package icu.h2l.login.auth.online.manager

import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.log.error
import icu.h2l.api.log.info
import icu.h2l.api.util.ConfigLoader
import icu.h2l.login.auth.online.api.YggdrasilExternalEntryRegistry
import icu.h2l.login.auth.online.config.EntryConfig
import icu.h2l.login.auth.online.config.YggdrasilDebug
import icu.h2l.login.auth.online.events.EntryRegisterEvent
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * EntryConfig 管理器，负责从 entry 文件夹中加载所有配置文件。
 *
 * 每个 Entry 配置都会注册一份 [HZLConfig] 到 [HZLConfigRegistry]，
 * 读取处通过 [getAllConfigs] / [getConfig] / [getConfigById] 获取最新值，
 * 以支持配置热重载。
 */
class EntryConfigManager(
    private val dataDirectory: Path,
    private val proxyServer: ProxyServer
) {
    private val entryConfigs = mutableMapOf<String, EntryConfig>()
    private val entryConfigAccesses = mutableMapOf<String, HZLConfig<EntryConfig>>()

    companion object {
        private const val ENTRY_FOLDER = "auth-yggd"
        private const val EXAMPLE_FOLDER = "example"
        private const val CONFIG_EXTENSION = ".toml"
        private const val REGISTRY_PREFIX = "auth-yggd-entry:"

        /**
         * 单个 Entry 配置在 [HZLConfigRegistry] 中的注册名。
         */
        fun entryConfigRegistryName(entryId: String): String {
            return "$REGISTRY_PREFIX${entryId.trim().lowercase()}"
        }
    }

    /**
     * 加载所有 entry 配置文件
     */
    fun loadAllConfigs() {
        val entryDir = dataDirectory.resolve(ENTRY_FOLDER)

        // 如果目录不存在，创建目录并生成默认配置
        if (Files.notExists(entryDir)) {
            Files.createDirectories(entryDir)
            createDefaultConfigs(entryDir)
            createExampleConfig(entryDir)
            YggdrasilDebug.log { "创建 auth-yggd 目录和默认配置文件" }
        }

        // 先将旧版 .conf Entry 配置迁移为 .toml，再扫描加载。
        migrateLegacyEntryConfigs(entryDir)
        scanAndLoadConfigs(entryDir)

        info { "成功加载 ${entryConfigs.size} 个 Entry 配置文件" }
    }

    /** 迁移 auth-yggd 目录（含 example）下的旧版 `.conf` 配置为 `.toml`。 */
    private fun migrateLegacyEntryConfigs(directory: Path) {
        if (!directory.isDirectory()) return
        runCatching {
            Files.walk(directory).use { paths ->
                paths.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".conf", ignoreCase = true) }
                    .forEach { legacy ->
                        val target = legacy.resolveSibling(legacy.fileName.toString().removeSuffix(".conf") + ".toml")
                        ConfigLoader.migrateLegacyConfIfNeeded(target)
                    }
            }
        }.onFailure { throwable ->
            YggdrasilDebug.log { "迁移旧版 Entry 配置失败: ${throwable.message}" }
        }
    }

    /**
     * 扫描目录并加载配置文件
     */
    private fun scanAndLoadConfigs(directory: Path) {
        if (!directory.isDirectory()) return

        directory.listDirectoryEntries().forEach { path ->
            when {
                // 跳过 example 文件夹
                path.isDirectory() && path.name.equals(EXAMPLE_FOLDER, ignoreCase = true) -> {
                    YggdrasilDebug.log { "跳过 example 文件夹: ${path.name}" }
                }
                // 加载 conf 配置文件
                path.name.endsWith(CONFIG_EXTENSION, ignoreCase = true) -> {
                    loadConfig(path)
                }
            }
        }
    }

    /**
     * 加载单个配置文件
     */
    private fun loadConfig(path: Path) {
        try {
            val config = ConfigLoader.loadConfig<EntryConfig>(
                dataDirectory = path.parent,
                fileName = path.fileName.toString(),
                // schema 检查与解析失败回退都需要默认对象；不要在这里抛异常，
                // 否则 ConfigLoader.warnSchemaMismatch 会把它误报为 “schema 检查失败”。
                defaultProvider = { EntryConfig() },
                forceSaveHook = { _, _ -> false }
            )

            val resolvedUrl = config.yggdrasil.url.trim()

            // 验证配置有效性
            // 检查 ID 是否重复
            if (entryConfigs.values.any { it.id.equals(config.id, ignoreCase = true) }) {
                error { "配置文件 ${path.fileName} 的 ID ${config.id} 与其他配置重复，跳过加载" }
                return
            }

            if (resolvedUrl.isBlank()) {
                error {
                    "配置文件 ${path.fileName} 的 yggdrasilAuth.url 为空，跳过加载。" +
                        "当前读取路径: ${path.toAbsolutePath()}。" +
                        "请确认你修改的是插件数据目录下的 auth-yggd/*.toml，且不要放在 auth-yggd/example 中；" +
                        "src/main/resources/example 下的示例文件也不会在运行时直接加载。"
                }
                return
            }

            val configName = path.fileName.toString().removeSuffix(CONFIG_EXTENSION)
            entryConfigs[configName] = config
            registerEntryConfigAccess(config, path)
            YggdrasilDebug.log { "成功加载配置: $configName (ID: ${config.id}, Name: ${config.name}, Url: $resolvedUrl)" }

            // 发布 Entry 注册事件，并等待相关注册与建表逻辑完成
            proxyServer.eventManager.fire(EntryRegisterEvent(configName, config)).join()
        } catch (e: Exception) {
            error(e) { "加载配置文件 ${path.fileName} 时出错: ${e.message}" }
        }
    }

    private fun registerEntryConfigAccess(config: EntryConfig, path: Path) {
        val access = object : HZLConfig<EntryConfig>(
            path.parent,
            path.fileName.toString(),
            { EntryConfig() },
        ) {}
        access.reload()
        entryConfigAccesses[config.id.lowercase()] = access
        HZLConfigRegistry.register(entryConfigRegistryName(config.id), access)
    }

    /**
     * 创建示例配置文件
     */
    private fun createExampleConfig(entryDir: Path) {
        val exampleDir = entryDir.resolve(EXAMPLE_FOLDER)
        Files.createDirectories(exampleDir)

        val examplePath = exampleDir.resolve("example$CONFIG_EXTENSION")
        createConfigFile(
            path = examplePath,
            config = EntryConfig()
        )

        YggdrasilDebug.log { "创建示例配置文件: ${examplePath.fileName}" }
    }

    /**
     * 创建默认配置文件（Mojang）
     */
    private fun createDefaultConfigs(entryDir: Path) {
        val mojangPath = entryDir.resolve("mojang$CONFIG_EXTENSION")
        val mojangConfig = EntryConfig().apply {
            id = "mojang"
            name = "Mojang Official"
            yggdrasil = EntryConfig.YggdrasilAuthConfig().apply {
                url = "https://sessionserver.mojang.com/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}"
            }
        }

        createConfigFile(
            path = mojangPath,
            config = mojangConfig
        )

        YggdrasilDebug.log { "创建默认配置文件: mojang.toml" }

        val littleskinPath = entryDir.resolve("littleskin$CONFIG_EXTENSION")
        val littleskinConfig = EntryConfig().apply {
            id = "littleskin"
            name = "Little Skin"
            yggdrasil = EntryConfig.YggdrasilAuthConfig().apply {
                url = "https://littleskin.cn/api/yggdrasil/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}"
            }
        }

        createConfigFile(
            path = littleskinPath,
            config = littleskinConfig
        )

        YggdrasilDebug.log { "创建默认配置文件: littleskin.toml" }

        val elyByPath = entryDir.resolve("elyby$CONFIG_EXTENSION")
        val elyByConfig = EntryConfig().apply {
            id = "elyby"
            name = "Ely.by"
            yggdrasil = EntryConfig.YggdrasilAuthConfig().apply {
                url = "https://authserver.ely.by/session/hasJoined?username={username}&serverId={serverId}{ip}"
            }
        }

        createConfigFile(
            path = elyByPath,
            config = elyByConfig
        )

        YggdrasilDebug.log { "创建默认配置文件: elyby.toml" }
    }

    private fun createConfigFile(path: Path, config: EntryConfig) {
        ConfigLoader.loadConfig(
            dataDirectory = path.parent,
            fileName = path.fileName.toString(),
            defaultProvider = { config },
            postLoadHook = { _, _, _ -> config },
            forceSaveHook = { _, _ -> true }
        )
    }

    /**
     * 获取所有加载的配置（含热重载后的最新值）
     */
    fun getAllConfigs(): Map<String, EntryConfig> {
        val merged = LinkedHashMap<String, EntryConfig>()
        entryConfigs.forEach { (key, base) ->
            merged[key] = latestConfig(base)
        }
        val builtInIds = entryConfigs.values.map { it.id.trim().lowercase() }.toSet()
        YggdrasilExternalEntryRegistry.all().forEach { external ->
            val id = external.config.id.trim().lowercase()
            if (id.isNotEmpty() && id !in builtInIds) {
                merged.putIfAbsent(id, external.config)
            }
        }
        return merged
    }

    /**
     * 根据配置名称获取配置（含热重载后的最新值）
     */
    fun getConfig(name: String): EntryConfig? {
        return entryConfigs[name]?.let(::latestConfig)
            ?: YggdrasilExternalEntryRegistry.find(name)?.config
    }

    /**
     * 根据 ID 获取配置（含热重载后的最新值）
     */
    fun getConfigById(id: String): EntryConfig? {
        return entryConfigs.values
            .find { it.id.equals(id, ignoreCase = true) }
            ?.let(::latestConfig)
            ?: YggdrasilExternalEntryRegistry.find(id)?.config
    }

    fun isBuiltInConfig(entryId: String): Boolean {
        return entryConfigs.values.any { it.id.equals(entryId, ignoreCase = true) }
    }

    /**
     * 重新加载所有配置：注销旧配置访问器并从磁盘重新加载。
     */
    fun reloadConfigs() {
        entryConfigs.values.forEach { base ->
            HZLConfigRegistry.unregister(entryConfigRegistryName(base.id))
        }
        entryConfigs.clear()
        entryConfigAccesses.clear()
        loadAllConfigs()
    }

    /**
     * 从已注册的 [HZLConfig] 读取最新值构造 EntryConfig。
     *
     * 入口 ID 保持不变（它同时是入口表名与渠道 ID 的一部分，变更需要重启/重建表）；
     * 其余字段均读取最新配置。
     */
    private fun latestConfig(base: EntryConfig): EntryConfig {
        val access = entryConfigAccesses[base.id.lowercase()] ?: return base
        return EntryConfig().apply {
            id = base.id
            name = (access.get("config.entry.name") as? String) ?: base.name
            backendAttemptList = EntryConfig.BackendAttemptListConfig().apply {
                enabled = (access.get("config.entry.backend-attempt-list.enabled") as? Boolean)
                    ?: base.backendAttemptList.enabled
                servers = ((access.get("config.entry.backend-attempt-list.servers") as? Iterable<*>)
                    ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                    ?.toMutableList()) ?: base.backendAttemptList.servers
            }
            yggdrasil = EntryConfig.YggdrasilAuthConfig().apply {
                url = (access.get("config.entry.yggdrasil.url") as? String) ?: base.yggdrasil.url
                passYggdrasilUuidToProfileResolve =
                    (access.get("config.entry.yggdrasil.pass-uuid") as? Boolean)
                        ?: base.yggdrasil.passYggdrasilUuidToProfileResolve
                timeout = (access.get("config.entry.yggdrasil.timeout") as? Int) ?: base.yggdrasil.timeout
                retry = (access.get("config.entry.yggdrasil.retry") as? Int) ?: base.yggdrasil.retry
                retryDelay = (access.get("config.entry.yggdrasil.retry-delay") as? Int) ?: base.yggdrasil.retryDelay
                proxy = EntryConfig.ProxyConfig().apply {
                    type = (access.get("config.entry.proxy.type") as? String) ?: base.yggdrasil.proxy.type
                    hostname = (access.get("config.entry.proxy.hostname") as? String) ?: base.yggdrasil.proxy.hostname
                    port = (access.get("config.entry.proxy.port") as? Int) ?: base.yggdrasil.proxy.port
                    username = (access.get("config.entry.proxy.username") as? String) ?: base.yggdrasil.proxy.username
                    password = (access.get("config.entry.proxy.password") as? String) ?: base.yggdrasil.proxy.password
                }
            }
        }
    }
}
