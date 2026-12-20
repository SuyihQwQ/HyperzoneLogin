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

import java.net.InetAddress

/**
 * safe 模块的 IP 归一化工具。
 *
 * 不同监听路径拿到的 IP 文本可能不同（例如 IPv6 的 `hostString` 与 `hostAddress`
 * 压缩/展开形式不同），如果直接作为 Map key，会导致同一玩家被当成不同 IP，
 * 或在同一连接重复判定时被误判为 IP 冲突。这里仅对 IP 字面量做归一化，避免对域名做 DNS 查询。
 */
object SafeIpUtil {
    private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun normalize(ip: String): String {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return trimmed
        if (!trimmed.contains(':') && !IPV4_LITERAL.matches(trimmed)) {
            return trimmed
        }
        return runCatching { InetAddress.getByName(trimmed).hostAddress }.getOrDefault(trimmed)
    }
}
