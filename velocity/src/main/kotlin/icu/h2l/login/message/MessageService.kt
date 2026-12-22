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

package icu.h2l.login.message

import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.proxy.Player
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.message.HyperZoneMessageService
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.config.MessagesConfig
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.logger.slf4j.ComponentLogger
import net.kyori.adventure.text.minimessage.MiniMessage
import icu.h2l.api.util.ConfigLoader
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.stream.Collectors
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension

class MessageService(
    private val dataDirectory: Path,
    private val logger: ComponentLogger
) : HyperZoneMessageService {
    private val miniMessage = MiniMessage.miniMessage()
    private val warnedMissingKeys = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var config: MessagesConfig = MessagesConfig()

    @Volatile
    private var locales: Map<String, ConfigurationNode> = emptyMap()

    fun load(config: MessagesConfig) {
        this.config = config
        ensureMessageDirectory()
        copyBundledLocalesIfMissing()
        locales = loadLocaleNodes()
        warnedMissingKeys.clear()
    }

    override fun reload() {
        load(config)
    }

    /**
     * 将 jar 内置语言文件中的缺失 key 补齐到磁盘语言文件（保留已有自定义值），并重新加载内存节点。
     * 返回实际创建或更新的语言文件数量。
     */
    fun regenerateBundledLocales(): Int {
        ensureMessageDirectory()
        var updatedCount = 0
        for (localeKey in BUNDLED_LOCALES) {
            val target = dataDirectory.resolve(MESSAGES_DIRECTORY).resolve("$localeKey.toml")
            val resourcePath = "$MESSAGES_DIRECTORY/$localeKey.toml"
            val stream = javaClass.classLoader.getResourceAsStream(resourcePath)
            if (stream == null) {
                logger.warn("Bundled locale resource '{}' was not found", resourcePath)
                continue
            }
            if (Files.notExists(target)) {
                stream.use { input -> Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING) }
                updatedCount += 1
                continue
            }
            val temp = Files.createTempFile(dataDirectory.resolve(MESSAGES_DIRECTORY), "bundled-$localeKey-", ".toml")
            try {
                stream.use { input -> Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING) }
                val bundledNode = ConfigLoader.readNode(temp, copyDefaults = false)
                val targetNode = ConfigLoader.readNode(target, copyDefaults = false)
                if (mergeMissingKeys(targetNode, bundledNode)) {
                    ConfigLoader.writeNode(target, targetNode, header = emptyList())
                    updatedCount += 1
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        load(config)
        return updatedCount
    }

    private fun mergeMissingKeys(target: ConfigurationNode, source: ConfigurationNode): Boolean {
        if (!source.isMap) {
            if (target.virtual()) {
                target.set(source.raw())
                return true
            }
            return false
        }
        var changed = false
        for ((key, child) in source.childrenMap()) {
            if (mergeMissingKeys(target.node(key), child)) {
                changed = true
            }
        }
        return changed
    }

    fun send(source: CommandSource, key: String, vararg placeholders: HyperZoneMessagePlaceholder) {
        source.sendMessage(render(source, key, *placeholders))
    }

    fun send(player: HyperZonePlayer, key: String, vararg placeholders: HyperZoneMessagePlaceholder) {
        player.sendMessage(render(player, key, *placeholders))
    }

    override fun render(key: String, vararg placeholders: HyperZoneMessagePlaceholder): Component {
        return renderInternal(null as String?, key, *toInternalPlaceholders(placeholders))
    }

    override fun render(source: CommandSource?, key: String, vararg placeholders: HyperZoneMessagePlaceholder): Component {
        val localeKey = (source as? Player)?.let(::resolvePlayerLocaleKey)
        return renderInternal(localeKey, key, *toInternalPlaceholders(placeholders))
    }

    override fun render(player: HyperZonePlayer, key: String, vararg placeholders: HyperZoneMessagePlaceholder): Component {
        return renderInternal(player.getProxyPlayerOrNull()?.let(::resolvePlayerLocaleKey), key, *toInternalPlaceholders(placeholders))
    }

    private fun renderInternal(localeKey: String?, key: String, vararg placeholders: MessagePlaceholder): Component {
        val template = resolveTemplate(localeKey, key)
        return miniMessage.deserialize(template, *placeholders.map { it.asTagResolver() }.toTypedArray())
    }

    internal fun resolveTemplate(localeKey: String?, key: String): String {
        val candidates = LinkedHashSet<String>()
        normalizeLocaleKey(localeKey)?.let(candidates::add)
        normalizeLocaleKey(config.defaultLocale)?.let(candidates::add)
        normalizeLocaleKey(config.fallbackLocale)?.let(candidates::add)
        candidates += DEFAULT_LOCALE

        for (candidate in candidates) {
            val template = findTemplate(candidate, key)
            if (!template.isNullOrBlank()) {
                return template
            }
        }

        val warningKey = "${normalizeLocaleKey(localeKey) ?: "default"}:$key"
        if (warnedMissingKeys.add(warningKey)) {
            logger.warn("Missing i18n message key '{}' for locale chain {}", key, candidates.joinToString(" -> "))
        }
        return "<red>Missing message:</red> <white>$key</white>"
    }

    internal fun normalizeLocaleKey(raw: String?): String? {
        val normalized = raw
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.replace('-', '_')
            ?.takeIf { it.isNotBlank() }
            ?: return null

        return when (normalized) {
            "en" -> "en_us"
            "zh" -> "zh_cn"
            else -> normalized
        }
    }

    private fun ensureMessageDirectory() {
        Files.createDirectories(dataDirectory.resolve(MESSAGES_DIRECTORY))
    }

    private fun copyBundledLocalesIfMissing() {
        for (localeKey in BUNDLED_LOCALES) {
            val target = dataDirectory.resolve(MESSAGES_DIRECTORY).resolve("$localeKey.toml")
            // 优先迁移用户自定义的旧版 HOCON 文案，避免被内置 TOML 覆盖。
            ConfigLoader.migrateLegacyConfIfNeeded(target)
            if (Files.exists(target)) {
                continue
            }

            val resourcePath = "$MESSAGES_DIRECTORY/$localeKey.toml"
            val resource = javaClass.classLoader.getResourceAsStream(resourcePath)
            if (resource == null) {
                logger.warn("Bundled locale resource '{}' was not found", resourcePath)
                continue
            }

            resource.use { input ->
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    private fun loadLocaleNodes(): Map<String, ConfigurationNode> {
        val localeDir = dataDirectory.resolve(MESSAGES_DIRECTORY)
        if (Files.notExists(localeDir)) {
            return emptyMap()
        }

        val loaded = linkedMapOf<String, ConfigurationNode>()

        // 先把目录内旧版 .conf 文案迁移为 .toml，再统一加载 .toml。
        Files.walk(localeDir).use { paths ->
            paths
                .filter { Files.isRegularFile(it) && it.extension.equals("conf", ignoreCase = true) }
                .forEach { legacy ->
                    val target = legacy.resolveSibling(legacy.fileName.toString().removeSuffix(".conf") + ".toml")
                    ConfigLoader.migrateLegacyConfIfNeeded(target)
                }
        }
        Files.walk(localeDir).use { paths ->
            paths
                .filter { Files.isRegularFile(it) && it.extension.equals("toml", ignoreCase = true) }
                .sorted(Comparator.comparing<Path, String> { it.toString() })
                .collect(Collectors.toList())
                .forEach { path ->
                    val localeKey = normalizeLocaleKey(path.nameWithoutExtension) ?: return@forEach
                    runCatching {
                        val node = ConfigLoader.readNode(path, copyDefaults = false)
                        val mergedNode = loaded.getOrPut(localeKey) { ConfigLoader.newNode(copyDefaults = false) }
                        mergedNode.mergeFrom(node)
                    }.onFailure { throwable ->
                        logger.error("Failed to load message locale {} from {}", localeKey, path, throwable)
                    }
                }
        }
        return loaded
    }

    private fun toInternalPlaceholders(placeholders: Array<out HyperZoneMessagePlaceholder>): Array<MessagePlaceholder> {
        return placeholders.map { placeholder ->
            when (placeholder) {
                is HyperZoneMessagePlaceholder.Text -> MessagePlaceholder.text(placeholder.name, placeholder.value)
                is HyperZoneMessagePlaceholder.ComponentValue -> MessagePlaceholder.component(placeholder.name, placeholder.value)
            }
        }.toTypedArray()
    }

    private fun resolvePlayerLocaleKey(player: Player): String? {
        if (!config.useClientLocale) {
            return null
        }

        // Velocity 在客户端尚未发送 ClientSettings 前会把 PlayerSettings 回退为内置默认值（en_us）；
        // 此时直接读取会把中文客户端在登录阶段误判成英文，从而发出英文提示。
        // 未发送设置时回退到服务端默认语言，等客户端设置到达后再按客户端语言渲染。
        val sentSettings = runCatching { player.hasSentPlayerSettings() }.getOrDefault(true)
        if (!sentSettings) {
            return null
        }

        val locale = runCatching { player.getEffectiveLocale() }.getOrNull()
            ?: resolvePlayerSettingsLocale(player)
        return normalizeLocaleKey(locale?.toLanguageTag())
    }

    private fun resolvePlayerSettingsLocale(player: Player): Locale? {
        return runCatching { player.getPlayerSettings().getLocale() }.getOrNull()
    }

    private fun findTemplate(localeKey: String, key: String): String? {
        val node = locales[localeKey] ?: return null
        return node.node(*key.split('.').toTypedArray()).string
    }

    companion object {
        private const val MESSAGES_DIRECTORY = "messages"
        private const val DEFAULT_LOCALE = "en_us"
        private val BUNDLED_LOCALES = listOf("en_us", "zh_cn")
    }
}


