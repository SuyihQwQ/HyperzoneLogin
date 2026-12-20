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

package icu.h2l.login.safe.service

import java.util.concurrent.ConcurrentHashMap

/**
 * 记录已经过入口防护（`OpenPreLoginEvent`）的连接 channel id。
 *
 * 用于避免兜底监听器对同一连接重复执行限流/冷却/strict 检查。
 * 连接断开或 channel 关闭时移除，保证集合不会无限增长。
 */
class GuardedChannels {
    private val channels = ConcurrentHashMap.newKeySet<String>()

    fun mark(channelId: String) {
        channels.add(channelId)
    }

    fun isGuarded(channelId: String): Boolean = channels.contains(channelId)

    fun remove(channelId: String) {
        channels.remove(channelId)
    }

    internal fun size(): Int = channels.size
}
