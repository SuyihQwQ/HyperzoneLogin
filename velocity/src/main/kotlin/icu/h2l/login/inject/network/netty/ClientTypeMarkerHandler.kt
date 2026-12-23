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

package icu.h2l.login.inject.network.netty

import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.manager.HyperZonePlayerManager
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import java.nio.charset.StandardCharsets

/**
 * 客户端类型协作标记处理器。
 *
 * 用于与 GeyserNetease（GN）等客户端侧扩展配合：客户端在 Java 登录完成后发送
 * `hzl:client-type` 自定义负载（当前约定 `netease` 表示网易基岩版），
 * 处理器据此更新当前会话的登录方式描述（[HyperZonePlayer.updateLoginMethod]），
 * 供进服广播等展示场景区分“国际基岩版 / 网易基岩版”。
 *
 * 该处理器只观察并透传消息，不消费/改写原始包；未识别的负载或非本频道消息原样放行。
 */
internal class ClientTypeMarkerHandler(
    private val playerLookup: (Channel) -> HyperZonePlayer? = {
        HyperZonePlayerManager.getByChannelOrNull(it)
    },
) : ChannelInboundHandlerAdapter() {
    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg is PluginMessagePacket && msg.channel == CLIENT_TYPE_CHANNEL) {
            runCatching {
                val content = msg.content()
                val bytes = ByteArray(content.readableBytes())
                content.getBytes(content.readerIndex(), bytes)
                val payload = String(bytes, StandardCharsets.UTF_8).trim()
                val method = resolveLoginMethod(payload)
                if (method != null) {
                    playerLookup(ctx.channel())?.updateLoginMethod(method)
                }
            }
        }
        if (msg is PluginMessagePacket && msg.channel == BACKEND_ROUTE_CHANNEL) {
            runCatching {
                val content = msg.content()
                val bytes = ByteArray(content.readableBytes())
                content.getBytes(content.readerIndex(), bytes)
                val payload = String(bytes, StandardCharsets.UTF_8).trim()
                val attempts = payload.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
                if (attempts.isNotEmpty()) {
                    playerLookup(ctx.channel())?.updateBackendAttempts(attempts)
                }
            }
        }
        ctx.fireChannelRead(msg)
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
        const val HANDLER_NAME: String = "hzl_client_type_marker"
    }
}
