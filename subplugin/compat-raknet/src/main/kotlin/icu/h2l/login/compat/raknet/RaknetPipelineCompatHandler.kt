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

package icu.h2l.login.compat.raknet

import icu.h2l.api.log.info
import icu.h2l.api.log.warn
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelPipeline

/**
 * Raknetify2 客户端 pipeline 顺序检查器。
 *
 * 实际的兼容机制由 [icu.h2l.api.net.ClientChannelHandlerRegistry.deferLoginHandlerUntilActive]
 * 完成：HZL 的 `h2l_login_handler` 被延迟到 `channelActive` 时才插到 `"handler"` 之前，
 * 因此 Raknetify2 在连接初始化阶段挂到 `"handler"` 前的
 * `raknetify-velocity-event-listener` 会先于 HZL 收到 `EncryptionResponsePacket`，
 * 从而捕获共享密钥并在 `ENCRYPTION_ENABLED` 时安装 `MultiChannellingEncryption`。
 *
 * 本处理器只做诊断：连接激活时若发现 `h2l_login_handler` 仍排在 Raknetify2 监听器之前，
 * 说明延迟安装未生效或顺序被其他插件改变，输出警告；调试模式下输出正确顺序日志。
 * 不修改 pipeline，避免触发 Netty 对非 `@Sharable` handler 的重复添加限制。
 */
internal class RaknetPipelineCompatHandler(
    private val enabled: () -> Boolean = { true },
    private val debugEnabled: () -> Boolean = { false },
    private val warnSink: (String) -> Unit = { message -> warn { message } },
    private val infoSink: (String) -> Unit = { message -> info { message } },
) : ChannelInboundHandlerAdapter() {
    private var inspected = false

    override fun channelActive(ctx: ChannelHandlerContext) {
        inspect(ctx)
        super.channelActive(ctx)
    }

    override fun channelRead(ctx: ChannelHandlerContext, msg: Any?) {
        if (!inspected) {
            inspect(ctx)
        }
        super.channelRead(ctx, msg)
    }

    private fun inspect(ctx: ChannelHandlerContext) {
        inspected = true
        if (!enabled()) {
            return
        }
        val pipeline = ctx.pipeline()
        val raknetifyName = findRaknetifyListenerName(pipeline) ?: return
        val names = pipeline.names()
        val hzlIndex = names.indexOf(HZL_LOGIN_HANDLER)
        val raknetifyIndex = names.indexOf(raknetifyName)
        if (hzlIndex < 0 || raknetifyIndex < 0) {
            return
        }

        if (hzlIndex < raknetifyIndex) {
            warnSink(
                "[CompatRaknet] 检测到 $HZL_LOGIN_HANDLER 位于 $raknetifyName 之前；" +
                    "Raknetify2 将无法捕获 EncryptionResponsePacket，请确认 compat-raknet 已启用且没有其他插件调整 pipeline"
            )
        } else if (debugEnabled()) {
            infoSink(
                "[CompatRaknet] pipeline 顺序正确: $raknetifyName 先于 $HZL_LOGIN_HANDLER " +
                    "(channel=${ctx.channel().id().asShortText()})"
            )
        }
    }

    private fun findRaknetifyListenerName(pipeline: ChannelPipeline): String? {
        if (pipeline.get(RAKNETIFY_LISTENER_NAME) != null) {
            return RAKNETIFY_LISTENER_NAME
        }
        for (name in pipeline.names()) {
            val handler = pipeline.get(name) ?: continue
            if (handler.javaClass.name == RAKNETIFY_LISTENER_CLASS) {
                return name
            }
        }
        return null
    }

    companion object {
        const val HZL_LOGIN_HANDLER: String = "h2l_login_handler"
        const val RAKNETIFY_LISTENER_NAME: String = "raknetify-velocity-event-listener"
        const val RAKNETIFY_LISTENER_CLASS: String =
            "com.ishland.raknetify.velocity.connection.RakNetVelocityChannelEventListener"
    }
}
