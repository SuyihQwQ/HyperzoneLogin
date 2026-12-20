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

package icu.h2l.login.ipjoin.config

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Comment

/**
 * 进服 IP 归属地广播模块配置（`ipjoin-broadcast.toml`）。
 *
 * 玩家可见的广播文案不在本文件中，统一放在 `messages/ipjoin-broadcast/` 下，
 * 由 `IpJoinBroadcastMessages` 通过消息服务按接收者语言渲染。
 */
@ConfigSerializable
data class IpJoinBroadcastConfig(
    @Comment("config.ipjoin.cache")
    val cache: CacheConfig = CacheConfig(),

    @Comment("config.ipjoin.location")
    val location: LocationConfig = LocationConfig(),
) {
    /**
     * 校验配置是否可用于查询；返回 `null` 表示有效。
     */
    fun validationError(): String? {
        if (cache.ttlSeconds < 0) {
            return "cache.ttl-seconds must be non-negative"
        }
        if (location.format.isBlank()) {
            return "location.format must not be blank"
        }
        if (location.fields.isEmpty()) {
            return "location.fields must not be empty"
        }
        location.fields.forEach { (placeholder, path) ->
            if (placeholder.isBlank()) {
                return "location.fields must not contain a blank placeholder"
            }
            if (path.isBlank()) {
                return "location.fields.$placeholder must not be blank"
            }
        }
        return null
    }

    @ConfigSerializable
    data class CacheConfig(
        @Comment("config.ipjoin.cache.ttl-seconds")
        val ttlSeconds: Long = 86_400,
    )

    @ConfigSerializable
    data class LocationConfig(
        @Comment("config.ipjoin.location.format")
        val format: String = "{region}",

        @Comment("config.ipjoin.location.fields")
        val fields: Map<String, String> = mapOf("region" to "region"),
    )
}
