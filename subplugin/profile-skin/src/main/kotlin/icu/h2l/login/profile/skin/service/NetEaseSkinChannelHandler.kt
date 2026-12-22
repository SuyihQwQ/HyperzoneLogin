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

package icu.h2l.login.profile.skin.service

import com.google.gson.JsonParser
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.player.ProfileSkinReadinessRegistry
import icu.h2l.login.profile.skin.config.ProfileSkinDebug
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * 网易基岩皮肤桥入口：GeyserNetease 扩展在登录完成（CONFIGURATION 阶段）把
 * 网易客户端 LoginPacket 里的皮肤转成 64×64 PNG，通过 `hzl:skin` 自定义负载发给 HZL。
 *
 * <p>Floodgate 的 Global API 皮肤上传只接受 Mojang 签名的身份链，网易登录链会被拒绝，
 * 所以网易玩家拿不到 Floodgate SkinApplyEvent。这里直接接收原始 PNG，交
 * [ProfileSkinService.acceptRawBedrockSkinAsync] 走 HZL 自己的 MineSkin 修复 + 晚到广播。</p>
 *
 * 负载为 UTF-8 JSON：`{"v":1,"model":"classic|slim","width":64,"height":32|64,"png":"<base64>"}`。
 */
class NetEaseSkinChannelHandler(
    private val service: ProfileSkinService,
    private val playerAccessor: HyperZonePlayerAccessor,
) : ChannelInboundHandlerAdapter() {
    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg is PluginMessagePacket && msg.channel == CHANNEL) {
            runCatching { handle(ctx, msg) }.onFailure { throwable ->
                ProfileSkinDebug.log { "[ProfileSkinFlow] hzl:skin parse failed: ${throwable.message}" }
            }
        }
        ctx.fireChannelRead(msg)
    }

    private fun handle(ctx: ChannelHandlerContext, packet: PluginMessagePacket) {
        val content = packet.content()
        ProfileSkinDebug.log { "[ProfileSkinFlow] hzl:skin received: bytes=${content.readableBytes()}" }
        if (content.readableBytes() <= 0 || content.readableBytes() > MAX_PAYLOAD_BYTES) return
        val bytes = ByteArray(content.readableBytes())
        content.getBytes(content.readerIndex(), bytes)
        val root = JsonParser.parseString(String(bytes, StandardCharsets.UTF_8)).asJsonObject
        if (root.getAsJsonPrimitive("v")?.asInt != 1) return
        val png64 = root.getAsJsonPrimitive("png")?.asString ?: return
        val png = Base64.getDecoder().decode(png64)
        if (png.isEmpty()) return
        val model = root.getAsJsonPrimitive("model")?.asString ?: "classic"
        val hyperPlayer = playerAccessor.getByChannelOrNull(ctx.channel())
        if (hyperPlayer == null) {
            ProfileSkinDebug.log { "[ProfileSkinFlow] hzl:skin ignored: no HyperZonePlayer for channel" }
            return
        }
        ProfileSkinDebug.log {
            "[ProfileSkinFlow] hzl:skin accepted: player=${hyperPlayer.logLabel}, model=$model, pngBytes=${png.size}"
        }
        // 核心放行前会查询该状态：已收到则等待 MineSkin 完成，未收到则只做短宽限。
        ProfileSkinReadinessRegistry.markReceived(hyperPlayer.loginIdentity.uuid)
        service.acceptRawBedrockSkinAsync(hyperPlayer, png, model)
    }

    companion object {
        const val CHANNEL: String = "hzl:skin"
        const val HANDLER_NAME: String = "hzl_netease_skin"
        private const val MAX_PAYLOAD_BYTES = 1024 * 1024
    }
}
