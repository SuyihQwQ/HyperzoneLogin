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

package icu.h2l.login.auth.nide8.manager

import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.config.HZLConfig
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.log.error
import icu.h2l.api.log.info
import icu.h2l.api.util.ConfigLoader
import icu.h2l.login.auth.nide8.config.EntryConfig
import icu.h2l.login.auth.nide8.config.Nide8Debug
import icu.h2l.login.auth.nide8.events.EntryRegisterEvent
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
        private const val ENTRY_FOLDER = "auth-nide8"
        private const val EXAMPLE_FOLDER = "example"
        private const val CONFIG_EXTENSION = ".toml"
        private const val REGISTRY_PREFIX = "auth-nide8-entry:"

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
            Nide8Debug.log { "创建 auth-nide8 目录和默认配置文件" }
        }

        // 先将旧版 .conf Entry 配置迁移为 .toml，再扫描加载。
        migrateLegacyEntryConfigs(entryDir)
        scanAndLoadConfigs(entryDir)

        info { "成功加载 ${entryConfigs.size} 个 Entry 配置文件" }
    }

    /** 迁移 auth-nide8 目录（含 example）下的旧版 `.conf` 配置为 `.toml`。 */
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
            Nide8Debug.log { "迁移旧版 Entry 配置失败: ${throwable.message}" }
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
                    Nide8Debug.log { "跳过 example 文件夹: ${path.name}" }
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

            val resolvedUrl = resolveNide8Url(config)
            config.nide8.url = resolvedUrl

            // 验证配置有效性
            // 检查 ID 是否重复
            if (entryConfigs.values.any { it.id.equals(config.id, ignoreCase = true) }) {
                error { "配置文件 ${path.fileName} 的 ID ${config.id} 与其他配置重复，跳过加载" }
                return
            }

            if (resolvedUrl.isBlank()) {
                error {
                    "配置文件 ${path.fileName} 的 nide8Auth.url 为空，跳过加载。" +
                        "当前读取路径: ${path.toAbsolutePath()}。" +
                        "请确认你修改的是插件数据目录下的 auth-nide8/*.toml，且不要放在 auth-nide8/example 中；" +
                        "src/main/resources/example 下的示例文件也不会在运行时直接加载。"
                }
                return
            }

            val configName = path.fileName.toString().removeSuffix(CONFIG_EXTENSION)
            entryConfigs[configName] = config
            registerEntryConfigAccess(config, path)
            Nide8Debug.log { "成功加载配置: $configName (ID: ${config.id}, Name: ${config.name}, Url: $resolvedUrl)" }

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

    private fun resolveNide8Url(config: EntryConfig): String {
        val serverId = config.nide8.serverId.trim()
        if (serverId.isEmpty()) return config.nide8.url.trim()
        if (serverId.length != 32) {
            error { "配置的 MC统一通行证 server-id 必须是 32 位字符: ${config.id}" }
            return ""
        }
        return buildNide8HasJoinedUrl(serverId, config.nide8.apiRoot)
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

        Nide8Debug.log { "创建示例配置文件: ${examplePath.fileName}" }
    }

    /**
     * 创建默认配置文件（MC统一通行证）。
     *
     * server-id 留空时该入口不会加载；请到 auth-nide8/nide8.toml 填入 Nide8Auth 使用的 32 位服务器 ID。
     */
    private fun createDefaultConfigs(entryDir: Path) {
        val nide8Path = entryDir.resolve("nide8$CONFIG_EXTENSION")
        val nide8Config = EntryConfig().apply {
            id = "nide8"
            name = "MC统一通行证"
            nide8 = EntryConfig.Nide8AuthConfig().apply {
                serverId = ""
            }
        }

        createConfigFile(
            path = nide8Path,
            config = nide8Config
        )

        Nide8Debug.log { "创建默认配置文件: nide8.toml（请填写 nide8.server-id）" }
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
        return entryConfigs.mapValues { (_, base) -> latestConfig(base) }
    }

    /**
     * 根据配置名称获取配置（含热重载后的最新值）
     */
    fun getConfig(name: String): EntryConfig? {
        return entryConfigs[name]?.let(::latestConfig)
    }

    /**
     * 根据 ID 获取配置（含热重载后的最新值）
     */
    fun getConfigById(id: String): EntryConfig? {
        return entryConfigs.values
            .find { it.id.equals(id, ignoreCase = true) }
            ?.let(::latestConfig)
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
            nide8 = EntryConfig.Nide8AuthConfig().apply {
                val configuredUrl = (access.get("config.entry.nide8.url") as? String) ?: base.nide8.url
                serverId = (access.get("config.entry.nide8.server-id") as? String) ?: base.nide8.serverId
                apiRoot = (access.get("config.entry.nide8.api-root") as? String) ?: base.nide8.apiRoot
                url = if (serverId.trim().isNotEmpty()) {
                    buildNide8HasJoinedUrl(serverId.trim(), apiRoot)
                } else {
                    configuredUrl
                }
                passNide8UuidToProfileResolve =
                    (access.get("config.entry.nide8.pass-uuid") as? Boolean)
                        ?: base.nide8.passNide8UuidToProfileResolve
                timeout = (access.get("config.entry.nide8.timeout") as? Int) ?: base.nide8.timeout
                retry = (access.get("config.entry.nide8.retry") as? Int) ?: base.nide8.retry
                retryDelay = (access.get("config.entry.nide8.retry-delay") as? Int) ?: base.nide8.retryDelay
                proxy = EntryConfig.ProxyConfig().apply {
                    type = (access.get("config.entry.proxy.type") as? String) ?: base.nide8.proxy.type
                    hostname = (access.get("config.entry.proxy.hostname") as? String) ?: base.nide8.proxy.hostname
                    port = (access.get("config.entry.proxy.port") as? Int) ?: base.nide8.proxy.port
                    username = (access.get("config.entry.proxy.username") as? String) ?: base.nide8.proxy.username
                    password = (access.get("config.entry.proxy.password") as? String) ?: base.nide8.proxy.password
                }
            }
        }
    }
}


internal fun buildNide8HasJoinedUrl(serverId: String, apiRoot: String): String {
    val root = apiRoot.trim().trimEnd('/').ifBlank { "https://auth.mc-user.com:233/$serverId" }
    return "$root/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}"
}
