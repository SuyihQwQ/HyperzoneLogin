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

package icu.h2l.login.floodgate.gn

import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.profile.HyperZoneUserServiceProvider
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import java.nio.charset.StandardCharsets

/**
 * GeyserNetease（GN）客户端侧协作负载处理器。
 *
 * 从核心 `ClientTypeMarkerHandler` 独立到 floodgate-gn 模块：
 * - `hzl:client-type`：`netease` 标记为 [HyperZoneLoginMethodKind.FLOODGATE_NETEASE]，
 *   `international` 标记为 [HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL]；
 * - `hzl:backend-route`：按行读取 Velocity 后端尝试列表（server 名，按顺序）。
 *
 * 处理器只观察并透传原始包；未识别的负载或非本频道消息原样放行。
 */
internal class FloodgateGnClientHandler(
    private val playerLookup: (Channel) -> HyperZonePlayer?,
) : ChannelInboundHandlerAdapter() {
    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg is PluginMessagePacket) {
            when (msg.channel) {
                CLIENT_TYPE_CHANNEL -> runCatching { handleClientType(ctx, msg) }
                BACKEND_ROUTE_CHANNEL -> runCatching { handleBackendRoute(ctx, msg) }
            }
        }
        ctx.fireChannelRead(msg)
    }

    private fun handleClientType(ctx: ChannelHandlerContext, packet: PluginMessagePacket) {
        val payload = readPayload(packet)
        val method = resolveLoginMethod(payload) ?: return
        val player = playerLookup(ctx.channel()) ?: return
        player.updateLoginMethod(method)
        // 若本次登录刚刚新建档案（例如阻塞流程中 GN 标记在建档之后才到达），
        // 将最终登录方式回写为该档案的注册方式。
        runCatching {
            HyperZoneUserServiceProvider.getOrNull()?.syncRegistrationLoginMethodFromSession(player)
        }
    }

    private fun handleBackendRoute(ctx: ChannelHandlerContext, packet: PluginMessagePacket) {
        val attempts = readPayload(packet).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        if (attempts.isNotEmpty()) {
            playerLookup(ctx.channel())?.updateBackendAttempts(attempts)
        }
    }

    private fun readPayload(packet: PluginMessagePacket): String {
        val content = packet.content()
        val bytes = ByteArray(content.readableBytes())
        content.getBytes(content.readerIndex(), bytes)
        return String(bytes, StandardCharsets.UTF_8).trim()
    }

    private fun resolveLoginMethod(payload: String): HyperZoneLoginMethod? {
        return when (payload.lowercase()) {
            "netease" -> HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_NETEASE)
            "international" -> HyperZoneLoginMethod(HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL)
            else -> null
        }
    }

    companion object {
        const val CLIENT_TYPE_CHANNEL: String = "hzl:client-type"
        const val BACKEND_ROUTE_CHANNEL: String = "hzl:backend-route"
        const val HANDLER_NAME: String = "hzl_floodgate_gn_client"
    }
}
