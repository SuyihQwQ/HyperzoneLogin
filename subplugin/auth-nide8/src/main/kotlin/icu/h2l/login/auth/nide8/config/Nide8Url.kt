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

package icu.h2l.login.auth.nide8.config

/**
 * 由 MC统一通行证 server-id / api-root 生成 Nide8Auth 的 hasJoined 验证 URL。
 *
 * Nide8Auth 客户端会把 Mojang 的 sessionserver 地址重写到 apiRoot 下；
 * 服务端只需要按相同规则请求 `sessionserver/session/minecraft/hasJoined`。
 */
internal fun buildNide8HasJoinedUrl(serverId: String, apiRoot: String): String {
    val root = apiRoot.trim().trimEnd('/').ifBlank { "https://auth.mc-user.com:233/$serverId" }
    return "$root/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}"
}
