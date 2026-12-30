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

package icu.h2l.login.auth.online.api

import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.login.auth.online.config.EntryConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 由其他模块（例如 auth-nide8）提供的 Yggdrasil 兼容入口。
 *
 * 入口仍使用 auth-yggd 的认证编排、Entry 表、凭证与绑定流程，但登录方式、
 * 渠道 ID 等元数据由外部模块指定；尝试顺序排在 auth-yggd 自带入口之后。
 */
data class YggdrasilExternalEntry(
    val config: EntryConfig,
    val loginMethod: HyperZoneLoginMethod? = null,
    val channelId: String = "yggdrasil:${config.id}",
    val profileChannel: String = "yggdrasil",
    val priority: Int = 100,
)

/**
 * 外部 Yggdrasil 入口注册表。
 *
 * auth-yggd 先加载自身入口；外部模块注册的入口会被追加到入口列表末尾，并在认证时
 * 作为独立的第二阶段尝试，因此自带 Yggdrasil 入口成功时不会触发外部入口。
 */
object YggdrasilExternalEntryRegistry {
    private val entries = ConcurrentHashMap<String, YggdrasilExternalEntry>()
    private val listeners = CopyOnWriteArrayList<(YggdrasilExternalEntry) -> Unit>()

    fun register(entry: YggdrasilExternalEntry) {
        val key = entry.config.id.trim().lowercase()
        if (key.isEmpty()) {
            throw IllegalArgumentException("外部 Yggdrasil 入口 id 不能为空")
        }
        entries[key] = entry
        listeners.forEach { listener ->
            runCatching { listener(entry) }
        }
    }

    fun unregister(entryId: String) {
        entries.remove(entryId.trim().lowercase())
    }

    fun find(entryId: String): YggdrasilExternalEntry? {
        return entries[entryId.trim().lowercase()]
    }

    fun isExternal(entryId: String): Boolean {
        return entries.containsKey(entryId.trim().lowercase())
    }

    fun all(): List<YggdrasilExternalEntry> {
        return entries.values.sortedWith(compareBy({ it.priority }, { it.config.id }))
    }

    /**
     * 监听已经/之后注册的外部入口；会重放当前已注册的入口，便于模块加载顺序
     * （auth-yggd 先注册、auth-nide8 后注册）都能被接管。
     */
    fun onRegister(listener: (YggdrasilExternalEntry) -> Unit) {
        if (listeners.none { it === listener }) {
            listeners += listener
        }
        all().forEach { entry ->
            runCatching { listener(entry) }
        }
    }

    fun clear() {
        entries.clear()
        listeners.clear()
    }
}
