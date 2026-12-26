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

package icu.h2l.login.profile.skin.config

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Comment

@ConfigSerializable
class ProfileSkinConfig {

    // 优先缓存并已携带签名的材质
    @Comment("config.skin.prefer-upstream-signed")
    var preferUpstreamSignedTextures: Boolean = true

    // 不修复的入口ID（mojang 官方与 floodgate 基岩版皮肤由上游签名）
    @Comment("config.skin.trusted-entries")
    var trustedSignedTextureEntries: Set<String> = setOf("mojang", "floodgate")

    // 修复非官方签名
    @Comment("config.skin.restore-unsigned")
    var restoreUnsignedTextures: Boolean = true

    // 未被引用的来源缓存保留天数；<= 0 表示不按时间淘汰
    @Comment("config.skin.cache-retention-days")
    var cacheRetentionDays: Int = 30

    // 晚到/原始皮肤玩家列表广播范围：same-server（仅同一后端，适合按后端隔离 Tab）或 all（全部在线玩家，适合全局 Tab）
    @Comment("config.skin.broadcast-scope")
    var broadcastScope: String = "same-server"

    // MineSkin 修复配置
    @Comment("config.skin.mineskin")
    var mineSkin: MineSkinConfig = MineSkinConfig()

    // 出网请求代理设置
    @Comment("config.skin.proxy")
    var proxy: ProxyConfig = ProxyConfig()

    // 模块调试日志
    @Comment("config.skin.debug")
    var debug: Boolean = false
}

/**
 * 出网请求代理设置。
 *
 * 字段语义与 auth-yggd 的 entry 级代理配置保持一致，
 * 供 MineSkin 调用与皮肤原图下载等所有出网请求共用。
 */
@ConfigSerializable
class ProxyConfig {
    // 设置代理类型
    // DIRECT - 直接连接、或没有代理
    // HTTP - 表示高级协议(如HTTP或FTP)的代理
    // SOCKS - 表示一个SOCKS (V4或V5)代理
    @Comment("config.skin.proxy.type")
    var type: String = "DIRECT"

    // 代理服务器地址
    @Comment("config.skin.proxy.hostname")
    var hostname: String = "127.0.0.1"

    // 代理服务器端口
    @Comment("config.skin.proxy.port")
    var port: Int = 1080

    // 代理鉴权用户名，留空则不进行鉴权
    @Comment("config.skin.proxy.username")
    var username: String = ""

    // 代理鉴权密码
    @Comment("config.skin.proxy.password")
    var password: String = ""
}

@ConfigSerializable
class MineSkinConfig {
    // 生成方式：URL 或 UPLOAD
    @Comment("config.skin.mineskin.method")
    var method: String = "URL"

    // MineSkin API 版本：V2（现行 /v2/generate）或 LEGACY_V1（旧 /generate/* 兼容接口）
    @Comment("config.skin.mineskin.api-version")
    var apiVersion: String = "V2"

    // 出错时改模式重试
    @Comment("config.skin.mineskin.retry-upload")
    var retryUploadOnUrlReadFailure: Boolean = true

    // URL 模式接口地址
    @Comment("config.skin.mineskin.url-endpoint")
    var urlEndpoint: String = "https://api.mineskin.org/v2/generate"

    // 上传模式接口地址
    @Comment("config.skin.mineskin.upload-endpoint")
    var uploadEndpoint: String = "https://api.mineskin.org/v2/generate"

    // 请求超时时间（毫秒）
    @Comment("config.skin.mineskin.timeout")
    var timeoutMillis: Long = 15000

    // HTTP User-Agent
    @Comment("config.skin.mineskin.user-agent")
    var userAgent: String = "HyperZoneLogin/1.0"
}

enum class MineSkinMethod {
    URL,
    UPLOAD;

    companion object {
        fun from(raw: String?): MineSkinMethod {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: URL
        }
    }
}

/**
 * MineSkin API 协议版本。
 *
 * - [V2]：现行 `POST /v2/generate`，统一 URL / 上传请求，`visibility` 使用字符串（`public`），
 *   响应纹理位于 `skin.texture.data.{value,signature}`；
 * - [LEGACY_V1]：旧版 `/generate/url`、`/generate/upload` 兼容接口，`visibility` 使用数字（`0`），
 *   响应纹理位于 `data.texture.{value,signature}`。
 *
 * 仅当显式配置 `api-version = LEGACY_V1` 时才使用旧版请求格式；端点仍由配置决定。
 */
enum class MineSkinApiVersion {
    V2,
    LEGACY_V1;

    companion object {
        fun from(raw: String?): MineSkinApiVersion {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: V2
        }
    }
}
