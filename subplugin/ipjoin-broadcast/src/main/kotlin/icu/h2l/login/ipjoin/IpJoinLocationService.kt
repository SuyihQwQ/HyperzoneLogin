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

package icu.h2l.login.ipjoin

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import icu.h2l.login.ipjoin.config.IpJoinBroadcastConfig
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * IP 归属地查询、格式化与内存缓存。
 *
 * 行为与原 ipjoin-broadcast 插件保持一致：
 * - 按 `cache.ttl-seconds` 缓存成功结果；`0` 不缓存；
 * - 按 `location.format` + `location.fields`（占位符 → JSON 路径）拼接归属地；
 * - 字段缺失/为 null 时替换为空串；结果折叠空白；结果为空视为查询失败；
 * - 失败结果不缓存，由调用方记录日志并按“未知”广播。
 */
class IpJoinLocationService(
    private val configProvider: () -> IpJoinBroadcastConfig,
    private val fetcher: IpJoinLocationFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class CachedLocation(val location: String, val expiresAtMillis: Long)

    private val cache = ConcurrentHashMap<String, CachedLocation>()

    fun lookup(ip: String): IpJoinLocationResult {
        val config = configProvider()
        config.validationError()?.let { error ->
            return IpJoinLocationResult.Failed("invalid config: $error")
        }

        val ttlMillis = config.cache.ttlSeconds.coerceAtLeast(0L) * 1000L
        if (ttlMillis > 0L) {
            val cached = cache[ip]
            if (cached != null) {
                if (cached.expiresAtMillis > clock()) {
                    return IpJoinLocationResult.Found(cached.location)
                }
                cache.remove(ip, cached)
            }
        }

        return try {
            val response = fetcher.fetch(ip)
            val location = renderLocation(config.location, response)
            if (ttlMillis > 0L) {
                cache[ip] = CachedLocation(location, clock() + ttlMillis)
            }
            IpJoinLocationResult.Found(location)
        } catch (exception: Exception) {
            IpJoinLocationResult.Failed(exception.message ?: exception.javaClass.simpleName)
        }
    }

    fun clearCache() {
        cache.clear()
    }

    private fun renderLocation(
        locationConfig: IpJoinBroadcastConfig.LocationConfig,
        response: JsonObject,
    ): String {
        var result = locationConfig.format
        locationConfig.fields.forEach { (placeholder, path) ->
            val value = resolveJsonPath(response, path)
            if (value != null && !value.isJsonNull && !value.isJsonPrimitive) {
                throw IOException("Configured location field is not a JSON primitive: $path")
            }
            val replacement = if (value == null || value.isJsonNull) "" else value.asString
            result = result.replace("{$placeholder}", replacement)
        }

        val normalized = result.replace(WHITESPACE_REGEX, " ").trim()
        if (normalized.isEmpty()) {
            throw IOException("API response did not contain any configured location fields")
        }
        return normalized
    }

    private fun resolveJsonPath(response: JsonObject, path: String): JsonElement? {
        var current: JsonElement = response
        for (segment in path.split(".")) {
            if (!current.isJsonObject) {
                return null
            }
            current = current.asJsonObject.get(segment) ?: return null
        }
        return current
    }

    private companion object {
        val WHITESPACE_REGEX = Regex("\\s+")
    }
}
