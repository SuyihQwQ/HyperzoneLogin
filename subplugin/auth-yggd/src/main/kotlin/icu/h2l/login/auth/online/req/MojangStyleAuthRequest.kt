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

package icu.h2l.login.auth.online.req

import com.google.common.net.UrlEscapers
import com.google.gson.Gson
import com.velocitypowered.api.util.GameProfile
import icu.h2l.login.auth.online.config.YggdrasilDebug
import icu.h2l.login.auth.online.record.YggdrasilFailureReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Mojang风格的Entry验证请求实现
 */
class MojangStyleAuthRequest(
    private val config: AuthServerConfig,
    private val httpClient: HttpClient,
    private val gson: Gson,
    private val userAgent: String = "HyperZoneLogin/1.0",
    private val preventProxy: Boolean = false
) : AuthenticationRequest {

    override suspend fun authenticate(
        username: String,
        serverId: String,
        playerIp: String?
    ): AuthenticationResult = withContext(Dispatchers.IO) {
        val maxAttempts = config.retry.coerceAtLeast(0) + 1
        var lastFailure: AuthenticationResult.Failure? = null
        for (attempt in 0 until maxAttempts) {
            val result = executeOnce(username, serverId, playerIp)
            if (result is AuthenticationResult.Success) {
                return@withContext result
            }
            val failure = result as? AuthenticationResult.Failure
                ?: return@withContext result
            lastFailure = failure
            val hasNextAttempt = attempt < maxAttempts - 1
            if (!hasNextAttempt || !isRetryable(failure)) {
                return@withContext failure
            }
            val retryDelayMs = config.retryDelay.toMillis().coerceAtLeast(0L)
            YggdrasilDebug.log {
                "[YggdrasilAuth] entry=${config.name} 第 ${attempt + 1} 次认证失败(${failure.reason.debugSummary()})，${retryDelayMs}ms 后重试"
            }
            if (retryDelayMs > 0L) {
                delay(retryDelayMs)
            }
        }
        lastFailure ?: AuthenticationResult.Failure(YggdrasilFailureReason.RequestFailed(null))
    }

    private suspend fun executeOnce(
        username: String,
        serverId: String,
        playerIp: String?,
    ): AuthenticationResult {
        return try {
            val url = buildAuthUrl(username, serverId, playerIp)
            YggdrasilDebug.log { "[YggdrasilAuth] 即将发起在线认证请求: entry=${config.name}, url=$url" }
            val request = buildHttpRequest(url)
            val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
            handleResponse(response, config.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AuthenticationResult.Failure(
                reason = YggdrasilFailureReason.RequestFailed(e.message),
                statusCode = null
            )
        }
    }

    private fun isRetryable(failure: AuthenticationResult.Failure): Boolean {
        val statusCode = failure.statusCode ?: return true
        return statusCode == 429 || statusCode >= 500
    }

    /**
     * 构建验证URL
     * 使用 EntryConfig.YggdrasilAuthConfig 中的 URL 模板替换占位符
     */
    private fun buildAuthUrl(username: String, serverId: String, playerIp: String?): String {
        val escapedUsername = UrlEscapers.urlFormParameterEscaper().escape(username)
        val escapedServerId = UrlEscapers.urlFormParameterEscaper().escape(serverId)

        // 替换模板中的占位符
        var url = config.url
            .replace("{username}", escapedUsername)
            .replace("{serverId}", escapedServerId)

        // 处理IP占位符：如果有IP则替换为&ip=xxx，否则替换为空字符串
        val ipParam = if (playerIp != null && preventProxy) {
            val escapedIp = UrlEscapers.urlFormParameterEscaper().escape(playerIp)
            "&ip=$escapedIp"
        } else {
            ""
        }
        url = url.replace("{ip}", ipParam)

        return url
    }

    /**
     * 构建HTTP请求
     */
    private fun buildHttpRequest(url: String): HttpRequest {
        val timeout = if (config.readTimeout.isZero || config.readTimeout.isNegative) {
            java.time.Duration.ofMillis(1)
        } else {
            config.readTimeout
        }
        return HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("User-Agent", userAgent)
            .GET()
            .build()
    }

    /**
     * 处理HTTP响应
     */
    private fun handleResponse(
        response: HttpResponse<String>,
        serverUrl: String
    ): AuthenticationResult {
        return when (response.statusCode()) {
            200 -> {
                val body = response.body()
                try {
                    val profile = gson.fromJson(body, GameProfile::class.java)
                    AuthenticationResult.Success(profile, serverUrl)
                } catch (e: Exception) {
                    AuthenticationResult.Failure(
                        reason = YggdrasilFailureReason.ResponseParseFailed(e.message),
                        statusCode = 200
                    )
                }
            }
            204 -> {
                // 离线模式用户尝试登录在线模式代理
                AuthenticationResult.Failure(
                    reason = YggdrasilFailureReason.NotPremium,
                    statusCode = 204
                )
            }
            else -> {
                AuthenticationResult.Failure(
                    reason = YggdrasilFailureReason.UnexpectedStatus(response.statusCode()),
                    statusCode = response.statusCode()
                )
            }
        }
    }
}
