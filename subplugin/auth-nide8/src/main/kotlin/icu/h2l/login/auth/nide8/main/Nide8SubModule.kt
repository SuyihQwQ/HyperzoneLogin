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

package icu.h2l.login.auth.nide8.main

import icu.h2l.api.HyperZoneApi
import icu.h2l.api.log.warn
import icu.h2l.api.message.HyperZoneModuleMessageResources
import icu.h2l.api.module.HyperSubModule
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.login.auth.nide8.config.EntryConfig
import icu.h2l.login.auth.nide8.config.Nide8ConfigLoader
import icu.h2l.login.auth.nide8.manager.EntryConfigManager
import icu.h2l.login.auth.nide8.util.ChannelIdUtil
import icu.h2l.login.auth.online.api.YggdrasilExternalEntry
import icu.h2l.login.auth.online.api.YggdrasilExternalEntryRegistry
import icu.h2l.login.auth.online.config.EntryConfig as YggdrasilEntryConfig

/**
 * MC统一通行证（Nide8Auth）模块。
 *
 * 该模块现在作为 auth-yggd 的外部 Yggdrasil 入口提供者：只负责读取 Nide8 配置、
 * 生成 hasJoined URL，并把入口注册到 [YggdrasilExternalEntryRegistry]。
 * 实际认证编排、Entry 表、凭证/绑定、提示消息和重试顺序统一由 auth-yggd 处理，
 * 且外部入口排在 auth-yggd 自带入口之后，避免两个认证模块并发触发重复提示。
 */
class Nide8SubModule : HyperSubModule {
    override fun register(api: HyperZoneApi) {
        val dataDirectory = api.dataDirectory
        HyperZoneModuleMessageResources.copyBundledLocales(dataDirectory, "auth-nide8", javaClass.classLoader)

        // 保持原有 auth-nide8.toml 模块配置文件存在（debug 等模块级配置）；认证编排使用 auth-yggd 配置。
        Nide8ConfigLoader.load(dataDirectory)

        val entryConfigManager = EntryConfigManager(dataDirectory, api.proxy)
        entryConfigManager.loadAllConfigs()
        val entries = entryConfigManager.getAllConfigs().values
        if (entries.isEmpty()) {
            warn { "auth-nide8 未找到有效入口；请在 auth-nide8/nide8.toml 配置 32 位 server-id" }
            return
        }
        entries.forEach { source ->
            YggdrasilExternalEntryRegistry.register(toExternalEntry(source))
        }
    }

    private fun toExternalEntry(source: EntryConfig): YggdrasilExternalEntry {
        val entryId = source.id.trim().lowercase().ifEmpty { "nide8" }
        val yggdrasilConfig = YggdrasilEntryConfig().apply {
            id = entryId
            name = source.name.trim().ifEmpty { "MC统一通行证" }
            backendAttemptList = YggdrasilEntryConfig.BackendAttemptListConfig().apply {
                enabled = source.backendAttemptList.enabled
                servers = source.backendAttemptList.servers.toMutableList()
            }
            yggdrasil = YggdrasilEntryConfig.YggdrasilAuthConfig().apply {
                url = source.nide8.resolvedUrl
                passYggdrasilUuidToProfileResolve = source.nide8.passNide8UuidToProfileResolve
                timeout = source.nide8.timeout
                retry = source.nide8.retry
                retryDelay = source.nide8.retryDelay
                proxy = YggdrasilEntryConfig.ProxyConfig().apply {
                    type = source.nide8.proxy.type
                    hostname = source.nide8.proxy.hostname
                    port = source.nide8.proxy.port
                    username = source.nide8.proxy.username
                    password = source.nide8.proxy.password
                }
            }
        }
        return YggdrasilExternalEntry(
            config = yggdrasilConfig,
            loginMethod = HyperZoneLoginMethod(
                kind = HyperZoneLoginMethodKind.NIDE8,
                detail = yggdrasilConfig.name,
            ),
            channelId = ChannelIdUtil.getChannelId(entryId),
            profileChannel = "nide8",
        )
    }
}
