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

import com.velocitypowered.proxy.connection.PlayerDataForwarding
import com.velocitypowered.proxy.protocol.ProtocolUtils
import icu.h2l.login.HyperZoneLoginMain
import io.netty.buffer.ByteBuf

private const val MODERN_FORWARDING_SIGNATURE_LENGTH = 32

/**
 * 从后端的 `velocity:player_info` 登录插件请求 payload 中解析请求的转发版本。
 *
 * 兼容 1 字节版本号（Velocity 旧行为）与 VarInt 编码；空 payload 或解析失败时回退默认版本。
 */
internal fun resolveRequestedForwardingVersionFromRequest(content: ByteBuf?): Int {
    if (content == null || content.readableBytes() <= 0) {
        return PlayerDataForwarding.MODERN_DEFAULT
    }
    val duplicate = content.duplicate()
    return runCatching { ProtocolUtils.readVarInt(duplicate) }
        .getOrDefault(PlayerDataForwarding.MODERN_DEFAULT)
}

/**
 * 从已生成的 modern forwarding 响应 payload（32 字节签名 + VarInt 版本 + ...）中解析版本。
 */
internal fun resolveRequestedForwardingVersionFromResponse(content: ByteBuf?): Int {
    if (content == null || content.readableBytes() <= MODERN_FORWARDING_SIGNATURE_LENGTH) {
        return PlayerDataForwarding.MODERN_DEFAULT
    }
    val duplicate = content.duplicate()
    duplicate.skipBytes(MODERN_FORWARDING_SIGNATURE_LENGTH)
    return runCatching { ProtocolUtils.readVarInt(duplicate) }
        .getOrDefault(PlayerDataForwarding.MODERN_DEFAULT)
}

/**
 * 解析转发给后端的玩家源 IP：优先使用 outpre.presented-player-ip，否则使用真实玩家 IP（去掉 IPv6 scope）。
 */
internal fun resolveForwardedPlayerIp(realPlayerIp: String): String {
    val scopeIdx = realPlayerIp.indexOf('%')
    val normalized = if (scopeIdx == -1) realPlayerIp else realPlayerIp.substring(0, scopeIdx)
    return HyperZoneLoginMain.getCoreConfig().vServer.outpre.resolveOutprePresentedPlayerIp(normalized)
}
