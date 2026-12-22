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

package icu.h2l.login.profile.skin.net

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import icu.h2l.api.log.warn
import icu.h2l.login.profile.skin.config.MineSkinApiVersion
import icu.h2l.login.profile.skin.config.MineSkinMethod
import icu.h2l.login.profile.skin.config.ProfileSkinConfig
import icu.h2l.login.profile.skin.data.ProfileSkinSource
import icu.h2l.login.profile.skin.data.ProfileSkinTextures
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.*
import javax.imageio.ImageIO

/**
 * 皮肤修复器抽象：输入上游皮肤来源，输出可注入的已签名纹理。
 */
fun interface ProfileSkinRestorer {
    fun restore(source: ProfileSkinSource): ProfileSkinTextures

    /**
     * 直接从内存中的 PNG 字节上传（网易基岩皮肤桥使用，不经过可公开访问的 URL）。
     * 默认不支持，现有 URL 恢复实现无需改动。
     */
    fun restoreUploaded(skinPng: ByteArray, model: String): ProfileSkinTextures =
        throw UnsupportedOperationException("raw skin upload not supported by this restorer")
}

internal class MineSkinRequestFailedException(
    val method: MineSkinMethod,
    val statusCode: Int,
    val body: String
) : IllegalStateException("MineSkin ${method.name} restore failed: HTTP $statusCode, body=$body")

/**
 * 判断 MineSkin URL 模式的 400 响应是否属于可通过 upload 模式重试的远端读图失败。
 *
 * 同时兼容两种响应结构：
 * - 旧版 V1：`errorCode` / `error` 顶层字段；
 * - 现行 V2：`errors: [{ code, message }]` 数组。
 */
internal fun shouldRetryUploadAfterUrlReadFailure(statusCode: Int, body: String): Boolean {
    if (statusCode != 400) {
        return false
    }

    val root = runCatching {
        JsonParser.parseString(body).asJsonObject
    }.getOrNull() ?: return body.contains("Invalid image file size: undefined", ignoreCase = true)

    val legacyErrorCode = root.getAsJsonPrimitive("errorCode")?.asString
    val legacyError = root.getAsJsonPrimitive("error")?.asString
    if (legacyErrorCode.equals("invalid_image", ignoreCase = true)
        && legacyError?.contains("Invalid image file size: undefined", ignoreCase = true) == true
    ) {
        return true
    }

    val errors = root.getAsJsonArray("errors") ?: return false
    return errors.any { element ->
        val error = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@any false
        val code = error.getAsJsonPrimitive("code")?.asString
        val message = error.getAsJsonPrimitive("message")?.asString
        code.equals("invalid_image", ignoreCase = true)
                && message?.contains("Invalid image file size: undefined", ignoreCase = true) == true
    }
}

private const val MINE_SKIN_MAX_RETRIES = 1
private const val MINE_SKIN_MIN_RETRY_DELAY_MILLIS = 500L
private const val MINE_SKIN_DEFAULT_RETRY_DELAY_MILLIS = 1_000L
private const val MINE_SKIN_MAX_RETRY_DELAY_MILLIS = 3_000L

/**
 * MineSkin 请求失败时是否属于可重试的瞬时错误（限流/超时/服务端错误）。
 */
internal fun isRetryableMineSkinStatus(statusCode: Int): Boolean {
    return statusCode == 408 || statusCode == 429 || statusCode in 500..599
}

/**
 * 解析 MineSkin 瞬时限流/服务端错误后的重试等待时间。
 *
 * 优先使用 `Retry-After` 响应头（秒），其次使用 V2 响应体 `rateLimit.delay.millis`；
 * 最终限制在 [MINE_SKIN_MIN_RETRY_DELAY_MILLIS]..[MINE_SKIN_MAX_RETRY_DELAY_MILLIS]，避免阻塞登录线程过久。
 */
internal fun resolveMineSkinRetryDelayMillis(
    retryAfterHeader: String?,
    body: String?,
): Long {
    val fromHeader = retryAfterHeader?.trim()?.toLongOrNull()?.let { it * 1_000L }
    if (fromHeader != null) {
        return fromHeader.coerceIn(MINE_SKIN_MIN_RETRY_DELAY_MILLIS, MINE_SKIN_MAX_RETRY_DELAY_MILLIS)
    }
    val fromBody = runCatching {
        JsonParser.parseString(body ?: "").asJsonObject
            .getAsJsonObject("rateLimit")
            ?.getAsJsonObject("delay")
            ?.getAsJsonPrimitive("millis")
            ?.asLong
    }.getOrNull()
    if (fromBody != null && fromBody > 0) {
        return fromBody.coerceIn(MINE_SKIN_MIN_RETRY_DELAY_MILLIS, MINE_SKIN_MAX_RETRY_DELAY_MILLIS)
    }
    return MINE_SKIN_DEFAULT_RETRY_DELAY_MILLIS
}

/**
 * 解析 MineSkin 成功响应中的已签名纹理。
 *
 * - V2：`{"success":true,"skin":{"texture":{"data":{"value":...,"signature":...}}}}`
 * - 旧版 V1：`{"success":true,"data":{"texture":{"value":...,"signature":...}}}`
 *
 * 缺少非空 `value` 或 `signature` 时直接抛错，避免把半残纹理写入缓存。
 */
internal fun parseRestoredMineSkinTextures(body: String): ProfileSkinTextures {
    val root = JsonParser.parseString(body).asJsonObject
    if (root.getAsJsonPrimitive("success")?.asBoolean == false) {
        throw IllegalStateException("MineSkin response indicates failure: $body")
    }

    val texture = root.getAsJsonObject("skin")
        ?.getAsJsonObject("texture")
        ?.getAsJsonObject("data")
        ?: root.getAsJsonObject("data")
            ?.getAsJsonObject("texture")
        ?: throw IllegalStateException("MineSkin response missing signed texture payload: $body")

    val value = texture.getAsJsonPrimitive("value")?.asString?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("MineSkin response missing value: $body")
    val signature = texture.getAsJsonPrimitive("signature")?.asString?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("MineSkin response missing signature: $body")
    return ProfileSkinTextures(value = value, signature = signature)
}

/**
 * MineSkin 皮肤生成客户端。
 *
 * 默认使用现行 V2 接口 `POST https://api.mineskin.org/v2/generate`（URL / 上传共用同一端点）；
 * 端点、请求方式、API 版本（V2 / LEGACY_V1）均来自 `profile-skin.toml` 的 `mineSkin` 配置。
 * 本类只负责出网请求、响应解析与 URL->UPLOAD 重试策略，不接触数据库与玩家状态。
 */
class MineSkinClient(
    private val config: ProfileSkinConfig,
    private val httpClient: HttpClient = HttpProxySupport.buildHttpClient(
        config.proxy,
        config.mineSkin.timeoutMillis
    )
) : ProfileSkinRestorer {

    override fun restore(source: ProfileSkinSource): ProfileSkinTextures {
        val body = when (MineSkinMethod.from(config.mineSkin.method)) {
            MineSkinMethod.URL -> restoreByUrlWithUploadRetry(source)
            MineSkinMethod.UPLOAD -> restoreByUpload(source)
        }
        return parseRestoredMineSkinTextures(body)
    }

    override fun restoreUploaded(skinPng: ByteArray, model: String): ProfileSkinTextures {
        return parseRestoredMineSkinTextures(restoreUploadBytes(skinPng, model))
    }

    private fun restoreByUrlWithUploadRetry(source: ProfileSkinSource): String {
        return runCatching {
            restoreByUrl(source)
        }.recoverCatching { throwable ->
            val failure = throwable as? MineSkinRequestFailedException
            if (failure?.method != MineSkinMethod.URL
                || !config.mineSkin.retryUploadOnUrlReadFailure
                || !shouldRetryUploadAfterUrlReadFailure(failure.statusCode, failure.body)
            ) {
                throw throwable
            }

            warn {
                "[ProfileSkinFlow] MineSkin URL restore hit remote-read failure, retrying with upload: source=${
                    describeSource(source)
                }, status=${failure.statusCode}, errorBody=${failure.body}"
            }
            restoreByUpload(source)
        }.getOrThrow()
    }

    private fun restoreByUrl(source: ProfileSkinSource): String {
        val apiVersion = MineSkinApiVersion.from(config.mineSkin.apiVersion)
        val payload = JsonObject().apply {
            addProperty("name", randomSkinName())
            addProperty("variant", source.model)
            when (apiVersion) {
                MineSkinApiVersion.V2 -> addProperty("visibility", V2_VISIBILITY_PUBLIC)
                MineSkinApiVersion.LEGACY_V1 -> addProperty("visibility", LEGACY_VISIBILITY_PUBLIC)
            }
            addProperty("url", source.skinUrl)
        }

        val request = HttpRequest.newBuilder()
            .uri(URI.create(config.mineSkin.urlEndpoint))
            .timeout(Duration.ofMillis(config.mineSkin.timeoutMillis))
            .header("User-Agent", config.mineSkin.userAgent)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
            .build()

        return sendWithRetry(MineSkinMethod.URL) { request }
    }

    private fun restoreByUpload(source: ProfileSkinSource): String {
        return restoreUploadBytes(requireValidSkin(source.skinUrl), source.model)
    }

    private fun restoreUploadBytes(bytes: ByteArray, model: String): String {
        validateSkinBytes(bytes)
        val apiVersion = MineSkinApiVersion.from(config.mineSkin.apiVersion)
        val visibility = when (apiVersion) {
            MineSkinApiVersion.V2 -> V2_VISIBILITY_PUBLIC
            MineSkinApiVersion.LEGACY_V1 -> LEGACY_VISIBILITY_PUBLIC.toString()
        }
        val boundary = "----HyperZoneLogin${UUID.randomUUID().toString().replace("-", "")}"
        val separator = "--$boundary\r\n"
        val end = "--$boundary--\r\n"
        val body = ByteArrayOutputStream().use { output ->
            output.write(separator.toByteArray(StandardCharsets.UTF_8))
            output.write("Content-Disposition: form-data; name=\"name\"\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            output.write(randomSkinName().toByteArray(StandardCharsets.UTF_8))
            output.write("\r\n".toByteArray(StandardCharsets.UTF_8))

            output.write(separator.toByteArray(StandardCharsets.UTF_8))
            output.write("Content-Disposition: form-data; name=\"variant\"\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            output.write(model.toByteArray(StandardCharsets.UTF_8))
            output.write("\r\n".toByteArray(StandardCharsets.UTF_8))

            output.write(separator.toByteArray(StandardCharsets.UTF_8))
            output.write(
                "Content-Disposition: form-data; name=\"visibility\"\r\n\r\n".toByteArray(StandardCharsets.UTF_8)
            )
            output.write(visibility.toByteArray(StandardCharsets.UTF_8))
            output.write("\r\n".toByteArray(StandardCharsets.UTF_8))

            output.write(separator.toByteArray(StandardCharsets.UTF_8))
            output.write(
                "Content-Disposition: form-data; name=\"file\"; filename=\"upload.png\"\r\n".toByteArray(
                    StandardCharsets.UTF_8
                )
            )
            output.write("Content-Type: image/png\r\n\r\n".toByteArray(StandardCharsets.UTF_8))
            output.write(bytes)
            output.write("\r\n".toByteArray(StandardCharsets.UTF_8))
            output.write(end.toByteArray(StandardCharsets.UTF_8))
            output.toByteArray()
        }

        val request = HttpRequest.newBuilder()
            .uri(URI.create(config.mineSkin.uploadEndpoint))
            .timeout(Duration.ofMillis(config.mineSkin.timeoutMillis))
            .header("User-Agent", config.mineSkin.userAgent)
            .header("Accept", "application/json")
            .header("Content-Type", "multipart/form-data; boundary=$boundary")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()

        return sendWithRetry(MineSkinMethod.UPLOAD) { request }
    }

    private fun sendWithRetry(method: MineSkinMethod, requestFactory: () -> HttpRequest): String {
        var attempt = 0
        while (true) {
            try {
                val response = httpClient.send(requestFactory(), HttpResponse.BodyHandlers.ofString())
                if (response.statusCode() in 200..299) {
                    return response.body()
                }
                val failure = MineSkinRequestFailedException(method, response.statusCode(), response.body())
                if (attempt >= MINE_SKIN_MAX_RETRIES || !isRetryableMineSkinStatus(response.statusCode())) {
                    throw failure
                }
                val delayMillis = resolveMineSkinRetryDelayMillis(
                    response.headers().firstValue("Retry-After").orElse(null),
                    response.body(),
                )
                warn {
                    "[ProfileSkinFlow] MineSkin ${method.name} transient failure HTTP ${response.statusCode()}, retrying in ${delayMillis}ms"
                }
                sleepBeforeRetry(delayMillis)
                attempt++
            } catch (e: java.io.IOException) {
                if (attempt >= MINE_SKIN_MAX_RETRIES) {
                    throw e
                }
                warn {
                    "[ProfileSkinFlow] MineSkin ${method.name} IO failure (${e.javaClass.simpleName}: ${e.message}), retrying in ${MINE_SKIN_DEFAULT_RETRY_DELAY_MILLIS}ms"
                }
                sleepBeforeRetry(MINE_SKIN_DEFAULT_RETRY_DELAY_MILLIS)
                attempt++
            }
        }
    }

    private fun sleepBeforeRetry(delayMillis: Long) {
        try {
            Thread.sleep(delayMillis)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("MineSkin retry interrupted", e)
        }
    }

    private fun requireValidSkin(skinUrl: String): ByteArray {
        val request = HttpRequest.newBuilder()
            .uri(URI.create(skinUrl))
            .timeout(Duration.ofMillis(config.mineSkin.timeoutMillis))
            .header("User-Agent", config.mineSkin.userAgent)
            .GET()
            .build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray())
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("Skin download failed: HTTP ${response.statusCode()}")
        }

        val bytes = response.body()
        validateSkinBytes(bytes)
        return bytes
    }

    private fun validateSkinBytes(bytes: ByteArray) {
        ByteArrayInputStream(bytes).use { input ->
            val image: BufferedImage = ImageIO.read(input)
                ?: throw IllegalStateException("Skin image decode failed")
            if (image.width != 64) {
                throw IllegalStateException("Skin width is not 64")
            }
            if (image.height != 32 && image.height != 64) {
                throw IllegalStateException("Skin height is not 64 or 32")
            }
        }
    }

    private fun randomSkinName(): String = UUID.randomUUID().toString().substring(0, 6)

    private fun describeSource(source: ProfileSkinSource): String {
        return "url=${source.skinUrl}, model=${source.model}"
    }

    private companion object {
        const val V2_VISIBILITY_PUBLIC = "public"
        const val LEGACY_VISIBILITY_PUBLIC = 0
    }
}
