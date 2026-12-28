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

package icu.h2l.login.util

import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.proxy.server.ServerInfo
import com.velocitypowered.api.util.GameProfile
import com.velocitypowered.proxy.VelocityServer
import com.velocitypowered.proxy.config.VelocityConfiguration
import com.velocitypowered.proxy.connection.PlayerDataForwarding

/**
 * HZL 内部的 Velocity `player-info-forwarding-mode` 抽象。
 *
 * 官方 Velocity 使用 `com.velocitypowered.proxy.config.PlayerInfoForwarding`，
 * Velocity-CTD 使用 `com.velocitypowered.api.proxy.server.PlayerInfoForwarding`，两者无法在
 * 同一份源码里直接引用为同一类型；统一按枚举名解析。CTD 还允许每个 RegisteredServer/ServerInfo
 * 单独设置 forwarding mode（`getPlayerInfoForwardingMode()`），因此不能只看全局配置。
 *
 * 注意：HZL 不支持 `none` 模式；`none` 会导致后端无法获取真实玩家身份，启动时会被拒绝。
 */
internal enum class ForwardingMode {
    LEGACY,
    BUNGEEGUARD,
    MODERN,
}

internal fun parseForwardingModeName(raw: String?): ForwardingMode? {
    val normalized = raw?.trim()?.uppercase()?.replace("-", "")?.replace("_", "") ?: return null
    return when (normalized) {
        "LEGACY" -> ForwardingMode.LEGACY
        "BUNGEEGUARD" -> ForwardingMode.BUNGEEGUARD
        "MODERN" -> ForwardingMode.MODERN
        else -> null
    }
}

internal fun requireSupportedForwardingMode(raw: String?, context: String): ForwardingMode {
    return parseForwardingModeName(raw) ?: throw IllegalStateException(
        "HyperZoneLogin 不支持 $context=${raw ?: "<null>"}；" +
            "player-info-forwarding-mode 必须为 modern、legacy 或 bungeeguard（不支持 none）。"
    )
}

internal fun globalForwardingMode(config: VelocityConfiguration): ForwardingMode {
    return requireSupportedForwardingMode(
        config.playerInfoForwardingMode?.toString(),
        "player-info-forwarding-mode",
    )
}

private fun rawServerForwardingModeName(server: RegisteredServer): String? {
    val method = server.javaClass.methods.firstOrNull {
        it.name == "getPlayerInfoForwardingMode" && it.parameterCount == 0
    } ?: return null
    return runCatching { method.invoke(server) }.getOrNull()?.toString()
}

/** 读取 CTD 的 per-server forwarding mode（反射探测，官方 Velocity 不存在该方法时返回 null）。 */
internal fun serverForwardingModeOrNull(server: RegisteredServer?): ForwardingMode? {
    if (server == null) return null
    val raw = rawServerForwardingModeName(server) ?: return null
    return requireSupportedForwardingMode(raw, "server ${server.serverInfo.name} 的 forwarding-mode")
}

internal fun serverInfoForwardingModeOrNull(serverInfo: ServerInfo?): ForwardingMode? {
    if (serverInfo == null) return null
    val method = serverInfo.javaClass.methods.firstOrNull {
        it.name == "getPlayerInfoForwardingMode" && it.parameterCount == 0
    } ?: return null
    val raw = runCatching { method.invoke(serverInfo) }.getOrNull()?.toString() ?: return null
    return requireSupportedForwardingMode(raw, "server ${serverInfo.name} 的 forwarding-mode")
}

/** 某个后端服务器的实际转发模式：CTD 优先取该服务器自己的配置，其次回退全局配置。 */
internal fun effectiveForwardingMode(config: VelocityConfiguration, server: RegisteredServer?): ForwardingMode {
    return serverForwardingModeOrNull(server) ?: globalForwardingMode(config)
}

/**
 * 启动时校验全局及 CTD 各服务器的 forwarding mode；拒绝 none / 未知值，避免运行时静默丢失玩家身份。
 */
internal fun validateForwardingConfiguration(server: VelocityServer) {
    globalForwardingMode(server.configuration)
    server.allServers.forEach { registered ->
        serverForwardingModeOrNull(registered)
    }
}

/**
 * 生成 legacy / BungeeGuard 转发用的 Handshake serverAddress。
 *
 * Velocity 原版在 `VelocityServerConnection.startHandshake` 里只是设置 Handshake 地址；
 * HZL 在 outpre 桥接/档案替换路径中自行构造 Handshake，所以必须按当前转发模式生成同样格式：
 * - LEGACY: host\0ip\0uuid\0properties-json
 * - BUNGEEGUARD: 在 LEGACY 基础上追加 bungeeguard-token property
 * - MODERN: 原样返回 host（通过 login plugin message 单独转发）
 */
internal fun buildForwardingHandshakeAddress(
    mode: ForwardingMode,
    host: String,
    playerIp: String,
    profile: GameProfile,
    forwardingSecret: ByteArray,
): String {
    return when (mode) {
        ForwardingMode.LEGACY ->
            PlayerDataForwarding.createLegacyForwardingAddress(host, playerIp, profile)

        ForwardingMode.BUNGEEGUARD ->
            PlayerDataForwarding.createBungeeGuardForwardingAddress(host, playerIp, profile, forwardingSecret)

        ForwardingMode.MODERN -> host
    }
}

internal fun isModernForwarding(mode: ForwardingMode): Boolean = mode == ForwardingMode.MODERN

internal fun isLegacyForwarding(mode: ForwardingMode): Boolean =
    mode == ForwardingMode.LEGACY || mode == ForwardingMode.BUNGEEGUARD
