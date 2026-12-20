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

package icu.h2l.login.config

import icu.h2l.api.util.ConfigLoader
import java.nio.file.Files
import java.nio.file.Path

/**
 * `start.toml` 加载器。
 *
 * 故意不依赖配置注释 i18n 服务，确保它是第一个被读取的配置文件：
 *  1. 注释为硬编码中英双语；
 *  2. 不依赖任何尚未初始化的服务；
 *  3. 使用 TOML 格式，旧版 `start.conf` 会自动迁移并备份为 `start.conf.bak`。
 */
object StartConfigLoader {

    private const val FILE_NAME = "start.toml"

    private val HEADER = listOf(
        "HyperZoneLogin — 启动前置配置 / Startup Pre-configuration",
        "",
        "此文件是 HyperZoneLogin 第一个被读取的配置文件，不受 i18n 系统影响。",
        "This file is the first configuration loaded by HyperZoneLogin and is NOT affected by the i18n system.",
        "",
        "请在完成所有设置后将 ready 设为 true，否则插件将拒绝启动。",
        "Set `ready = true` after finishing all settings, or the plugin will refuse to start.",
        "",
        "字段说明 / Fields:",
        "  language : 配置注释语言（zh_cn / en_us），影响其他配置文件首次生成时的注释语言。",
        "             Locale key for config comment translation (e.g. zh_cn, en_us).",
        "  ready    : 就绪标志，必须为 true 插件才会正常启动。",
        "             Must be true for the plugin to start normally.",
        "",
        "文档 / Documentation : https://docs.h2l.icu",
        "GitHub              : https://github.com/HyperZoneLogin/HyperzoneLogin",
        "Discord             : https://discord.gg/dCAeNyR9TA",
        "QQ 群               : https://qm.qq.com/q/GZWVfEyokS",
    )

    /**
     * 从 [dataDirectory] 加载 `start.toml`。
     *
     * 若文件不存在，会自动生成包含默认值（`ready = false`）的带注释文件，并返回该默认值。
     * 调用方应在拿到结果后立即检查 [StartConfig.ready]。
     */
    fun load(dataDirectory: Path): StartConfig {
        Files.createDirectories(dataDirectory)
        val filePath = dataDirectory.resolve(FILE_NAME)
        val migrated = ConfigLoader.migrateLegacyConfIfNeeded(filePath, header = HEADER)
        val fileNotExists = Files.notExists(filePath)
        val node = if (fileNotExists) ConfigLoader.newNode() else ConfigLoader.readNode(filePath)

        val language = node.node("language").string?.takeIf { it.isNotBlank() } ?: "zh_cn"
        val ready = node.node("ready").getBoolean(false)
        val config = StartConfig(language = language, ready = ready)

        if (fileNotExists || migrated || node.node("language").virtual() || node.node("ready").virtual()) {
            node.node("language").set(config.language)
            node.node("language").comment("配置注释语言：zh_cn（简体中文）/ en_us（English）")
            node.node("ready").set(config.ready)
            node.node("ready").comment("就绪标志：完成配置后改为 true，插件才会正常启动")
            ConfigLoader.writeNode(filePath, node, header = HEADER)
        }

        return config
    }
}
