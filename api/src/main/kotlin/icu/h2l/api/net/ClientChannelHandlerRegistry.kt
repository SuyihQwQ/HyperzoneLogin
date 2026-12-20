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

package icu.h2l.api.net

import io.netty.channel.Channel
import io.netty.channel.ChannelHandler

/**
 * 客户端连接 pipeline 的 handler 注册器。
 *
 * 核心接管客户端 `ChannelInitializer` 后，模块可以通过它注册一个带名字的 handler 工厂，
 * 之后每条新建的客户端连接（包括 RakNet/UDP 连接）在 `"handler"` 之前都会被挂载该 handler。
 *
 * 注册与卸载只影响**之后**新建的连接；同名注册会替换旧工厂。
 */
interface ClientChannelHandlerRegistry {
    /**
     * 注册一个客户端 handler 工厂（挂载在 `"handler"` 之前）。
     */
    fun register(name: String, factory: (Channel) -> ChannelHandler)

    /**
     * 卸载指定名称的客户端 handler 工厂。名称不存在时不做任何事。
     */
    fun unregister(name: String)

    /**
     * 设置是否把核心的 HZL 登录处理器延迟到连接激活（`channelActive`）时再插入 `"handler"` 之前。
     *
     * 延迟插入时，其他插件（例如 Raknetify2）在连接初始化阶段挂到 `"handler"` 之前的 handler
     * 会先于 HZL 登录处理器收到 `EncryptionResponsePacket` 等登录包，从而避免登录/加密/压缩事件链
     * 被 HZL 提前消费。默认 `enabled = true`。
     *
     * 该开关可重复调用以动态切换，仅影响之后新建的连接；已建立的连接不会被回改。
     * 不支持客户端注入的运行时必须抛出 [UnsupportedOperationException]。
     */
    fun deferLoginHandlerUntilActive(enabled: Boolean = true)

    companion object {
        /** 未提供客户端注入能力时的占位实现；一旦使用即抛错，避免静默失效。 */
        val UNSUPPORTED: ClientChannelHandlerRegistry = object : ClientChannelHandlerRegistry {
            override fun register(name: String, factory: (Channel) -> ChannelHandler) {
                throw UnsupportedOperationException(
                    "当前运行时未提供客户端 channel handler 注入能力（ClientChannelHandlerRegistry 为 UNSUPPORTED），无法注册 '$name'。"
                )
            }

            override fun unregister(name: String) {
                throw UnsupportedOperationException(
                    "当前运行时未提供客户端 channel handler 注入能力（ClientChannelHandlerRegistry 为 UNSUPPORTED），无法卸载 '$name'。"
                )
            }

            override fun deferLoginHandlerUntilActive(enabled: Boolean) {
                throw UnsupportedOperationException(
                    "当前运行时未提供客户端 channel handler 注入能力（ClientChannelHandlerRegistry 为 UNSUPPORTED），无法设置延迟登录处理器插入。"
                )
            }
        }
    }
}
