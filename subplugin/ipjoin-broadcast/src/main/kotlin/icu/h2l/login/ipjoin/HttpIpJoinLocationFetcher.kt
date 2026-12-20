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
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * 默认的 IP 归属地获取器：固定请求 uapis.cn 的 IP 信息接口。
 *
 * 连接/读取超时固定为 3 秒（与原 ipjoin-broadcast 插件一致），接口地址不可配置。
 * [apiUrlTemplate] 仅用于单元测试指向本地测试服务，生产路径使用默认常量。
 */
class HttpIpJoinLocationFetcher(
    private val apiUrlTemplate: String = DEFAULT_API_URL_TEMPLATE,
    private val connectTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) : IpJoinLocationFetcher {
    override fun fetch(ip: String): JsonObject {
        val encodedIp = URLEncoder.encode(ip, StandardCharsets.UTF_8)
        val uri = try {
            URI.create(apiUrlTemplate.replace("{ip}", encodedIp))
        } catch (exception: IllegalArgumentException) {
            throw IOException("Invalid API URL", exception)
        }

        val connection = try {
            uri.toURL().openConnection() as HttpURLConnection
        } catch (exception: Exception) {
            throw IOException("Failed to open API connection: ${exception.message}", exception)
        }
        connection.requestMethod = "GET"
        connection.connectTimeout = connectTimeoutMillis
        connection.readTimeout = readTimeoutMillis
        connection.setRequestProperty("Accept", "application/json")

        try {
            val statusCode = connection.responseCode
            if (statusCode < 200 || statusCode >= 300) {
                throw IOException("API returned HTTP $statusCode")
            }

            val body = connection.inputStream.use { it.readAllBytes() }
            val response: JsonElement = try {
                JsonParser.parseString(String(body, StandardCharsets.UTF_8))
            } catch (exception: JsonParseException) {
                throw IOException("API returned invalid JSON", exception)
            }
            if (!response.isJsonObject) {
                throw IOException("API response must be a JSON object")
            }

            val json = response.asJsonObject
            val status = json.get("status")
            if (status != null && status.isJsonPrimitive && "fail".equals(status.asString, ignoreCase = true)) {
                val message = json.get("message")?.takeIf { it.isJsonPrimitive }?.asString
                throw IOException("API lookup failed: ${message ?: "unspecified error"}")
            }
            return json
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val DEFAULT_API_URL_TEMPLATE: String = "https://uapis.cn/api/v1/network/ipinfo?ip={ip}"
        const val DEFAULT_TIMEOUT_MILLIS: Int = 3_000
    }
}
