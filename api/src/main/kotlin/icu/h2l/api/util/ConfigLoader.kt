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

package icu.h2l.api.util

import icu.h2l.api.log.info
import icu.h2l.api.log.warn
import org.spongepowered.configurate.CommentedConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.ConfigurationOptions
import org.spongepowered.configurate.hocon.HoconConfigurationLoader
import org.spongepowered.configurate.kotlin.dataClassFieldDiscoverer
import org.spongepowered.configurate.objectmapping.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * 统一配置加载器（TOML）。
 *
 * 负责：
 * - 使用 [TomlNodeCodec] 读写 `.toml` 配置；
 * - 自动把旧版 `.conf`（HOCON）配置迁移为 `.toml` 并备份旧文件；
 * - 首次创建/重新生成时写入默认值与注释翻译；
 * - 检测配置文件与当前 schema 的缺失/多余键并告警。
 *
 * 配置模型仍使用 Configurate 的 `@ConfigSerializable` 与 `@Comment`，业务代码只需通过
 * Comment id 读取配置，不直接依赖 TOML 库。
 */
object ConfigLoader {
    /** 配置文件头注释（生成配置时写入）。 */
    @PublishedApi
    internal val DEFAULT_CONFIG_HEADER = listOf(
        "HyperZoneLogin 配置文件（TOML） / Configuration file (TOML)",
        "修改后可使用 /hzl reload 重载支持热重载的配置；部分配置需要重启生效。",
        "Use /hzl reload to apply supported changes; some settings require a restart.",
        "已注册配置可用 /hzl config regenerate 修复缺失/多余键并刷新注释；",
        "未注册的模块配置可删除同名 .toml 后重启重新生成。",
        "Registered configs can be repaired with /hzl config regenerate;",
        "delete an unregistered module .toml and restart to regenerate it.",
    )

    private val objectMapperFactory by lazy {
        ObjectMapper.factoryBuilder()
            .addDiscoverer(dataClassFieldDiscoverer())
            .build()
    }

    /**
     * 加载（或首次生成）TOML 配置文件。
     *
     * @param dataDirectory 数据目录
     * @param fileName 配置文件名（如 `"core.toml"`）
     * @param nodePath 配置文件内的子节点路径；默认根节点
     * @param defaultProvider 默认配置对象
     * @param postLoadHook 加载完成后的回调，可修改/替换配置对象
     * @param forceSaveHook 是否写回文件；默认仅首次创建/迁移时写回
     */
    inline fun <reified T : Any> loadConfig(
        dataDirectory: Path,
        fileName: String,
        nodePath: Array<String> = emptyArray(),
        defaultProvider: () -> T,
        noinline postLoadHook: ((ConfigurationNode, T, Boolean) -> T)? = null,
        noinline forceSaveHook: ((ConfigurationNode, Boolean) -> Boolean) = { _, firstCreation -> firstCreation }
    ): T {
        val path = dataDirectory.resolve(fileName)
        val migrated = migrateLegacyConfIfNeeded(path)
        val fileNotExists = Files.notExists(path)
        val node = if (fileNotExists) newNode() else readNode(path)
        val targetNode = if (nodePath.isEmpty()) node else node.node(*nodePath)

        val firstCreation = fileNotExists || migrated || targetNode.virtual()

        // schema 比对必须在反序列化之前：ObjectMapper 在 copyDefaults=true 时可能向节点补入默认值。
        warnSchemaMismatch(fileName, targetNode, nodePath, defaultProvider)

        val loaded = runCatching { targetNode.get(T::class.java) }.getOrNull() ?: defaultProvider()

        val finalConfig = postLoadHook?.invoke(targetNode, loaded, firstCreation) ?: loaded
        val shouldSave = forceSaveHook(targetNode, firstCreation)

        if (shouldSave) {
            targetNode.set(finalConfig)
            translateNodeComments(node, ConfigCommentTranslatorProvider.getOrNull())
            writeNode(path, node)
        }
        return finalConfig
    }

    /** 创建一个带默认 ObjectMapper 序列化器的空 Configurate 节点。 */
    fun newNode(copyDefaults: Boolean = true): CommentedConfigurationNode {
        return CommentedConfigurationNode.root(defaultOptions(copyDefaults))
    }

    /**
     * 读取 TOML 节点；若 `.toml` 不存在但同名 `.conf` 存在，会先自动迁移。
     */
    fun readNode(path: Path, copyDefaults: Boolean = true): CommentedConfigurationNode {
        migrateLegacyConfIfNeeded(path)
        if (Files.notExists(path) || Files.size(path) == 0L) {
            return newNode(copyDefaults)
        }
        return TomlNodeCodec.read(path, defaultOptions(copyDefaults))
    }

    /**
     * 写入 TOML 节点。
     *
     * @param header 文件头注释行；默认写入通用配置文件头
     */
    fun writeNode(
        path: Path,
        node: CommentedConfigurationNode,
        header: List<String> = DEFAULT_CONFIG_HEADER,
    ) {
        TomlNodeCodec.write(path, node, header)
    }

    /**
     * 若 [tomlPath] 不存在但同名 `.conf` 存在，则将旧 HOCON 配置迁移为 TOML，
     * 并把旧文件重命名为 `.conf.bak`。
     *
     * @return 是否执行了迁移
     */
    fun migrateLegacyConfIfNeeded(
        tomlPath: Path,
        header: List<String> = emptyList(),
    ): Boolean {
        if (Files.exists(tomlPath)) return false
        val legacyPath = legacyConfPath(tomlPath)
        if (!Files.isRegularFile(legacyPath)) return false

        return runCatching {
            val legacyNode = HoconConfigurationLoader.builder()
                .path(legacyPath)
                .build()
                .load() as CommentedConfigurationNode
            TomlNodeCodec.write(tomlPath, legacyNode, header)
            val backupPath = legacyPath.resolveSibling(legacyPath.fileName.toString() + ".bak")
            Files.move(legacyPath, backupPath, StandardCopyOption.REPLACE_EXISTING)
            info {
                "[ConfigLoader] 已将旧版 HOCON 配置迁移为 TOML：${tomlPath.fileName} " +
                    "（旧文件已备份为 ${backupPath.fileName}）"
            }
            true
        }.onFailure { throwable ->
            warn {
                "[ConfigLoader] 迁移旧版配置失败：$legacyPath -> $tomlPath（${throwable.message}）；" +
                    "将按新配置处理"
            }
        }.getOrDefault(false)
    }

    private fun legacyConfPath(tomlPath: Path): Path {
        val name = tomlPath.fileName.toString()
        val legacyName = if (name.endsWith(".toml")) {
            name.removeSuffix(".toml") + ".conf"
        } else {
            "$name.conf"
        }
        return tomlPath.resolveSibling(legacyName)
    }

    @PublishedApi
    internal inline fun <reified T : Any> warnSchemaMismatch(
        fileName: String,
        targetNode: ConfigurationNode,
        nodePath: Array<String>,
        defaultProvider: () -> T,
    ) {
        if (targetNode.virtual() || !targetNode.isMap) return
        runCatching {
            val expectedNode = newNode()
            expectedNode.set(T::class.java, defaultProvider())

            val missingKeys = mutableListOf<String>()
            val extraKeys = mutableListOf<String>()
            collectSchemaMismatch(expectedNode, targetNode, "", missingKeys, extraKeys)

            if (extraKeys.isNotEmpty() || missingKeys.isNotEmpty()) {
                warn {
                    buildString {
                        append("[ConfigLoader] 检测到 \"$fileName\" 与当前版本 schema 不一致")
                        if (nodePath.isNotEmpty()) append(" (node: ${nodePath.joinToString(".")})")
                        append("。请运行 /hzl config regenerate 一键修复")
                        append("（保留旧值、删除多余项、补齐缺失默认值）。")
                        if (extraKeys.isNotEmpty()) append(" 多余键: $extraKeys.")
                        if (missingKeys.isNotEmpty()) append(" 缺失键: $missingKeys.")
                    }
                }
            }
        }.onFailure { throwable ->
            warn { "[ConfigLoader] 检查 \"$fileName\" schema 失败：${throwable.message}" }
        }
    }

    @PublishedApi
    internal fun defaultOptions(copyDefaults: Boolean = true): ConfigurationOptions {
        return ConfigurationOptions.defaults()
            .shouldCopyDefaults(copyDefaults)
            .serializers { serializers -> serializers.registerAnnotatedObjects(objectMapperFactory) }
    }

    @PublishedApi
    internal fun translateNodeComments(
        node: CommentedConfigurationNode,
        translator: ConfigCommentTranslator?,
    ) {
        if (translator == null) return
        val comment = node.comment()
        if (comment != null) {
            val translated = translator.translate(comment.trim())
            if (translated != null) {
                node.comment(translated)
            }
        }
        if (node.isMap) {
            node.childrenMap().values.forEach { child -> translateNodeComments(child, translator) }
        } else if (node.isList) {
            node.childrenList().forEach { child -> translateNodeComments(child, translator) }
        }
    }

    /**
     * 递归比对期望树与实际树的键，收集缺失键与多余键（含嵌套层级，路径以 `.` 连接）。
     */
    @PublishedApi
    internal fun collectSchemaMismatch(
        expected: ConfigurationNode,
        actual: ConfigurationNode,
        path: String,
        missing: MutableList<String>,
        extra: MutableList<String>,
    ) {
        if (!expected.isMap || !actual.isMap) return

        val expectedChildren = expected.childrenMap()
        val actualChildren = actual.childrenMap()

        expectedChildren.forEach { (key, _) ->
            if (!actualChildren.containsKey(key)) {
                missing.add(joinKeyPath(path, key.toString()))
            }
        }
        actualChildren.forEach { (key, _) ->
            if (!expectedChildren.containsKey(key)) {
                extra.add(joinKeyPath(path, key.toString()))
            }
        }

        expectedChildren.forEach { (key, expectedChild) ->
            val actualChild = actualChildren[key] ?: return@forEach
            if (expectedChild.isMap && actualChild.isMap) {
                collectSchemaMismatch(expectedChild, actualChild, joinKeyPath(path, key.toString()), missing, extra)
            }
        }
    }

    @PublishedApi
    internal fun joinKeyPath(parent: String, key: String): String =
        if (parent.isEmpty()) key else "$parent.$key"
}
