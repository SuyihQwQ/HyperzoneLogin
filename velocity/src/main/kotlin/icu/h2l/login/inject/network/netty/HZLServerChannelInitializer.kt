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

import com.google.common.collect.Multimap
import com.velocitypowered.proxy.network.ConnectionManager
import com.velocitypowered.proxy.network.Endpoint
import icu.h2l.api.log.warn
import icu.h2l.login.reflect.FuzzyLookup
import icu.h2l.login.reflect.VelocityInternalAccess
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import java.lang.reflect.Method
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 客户端（玩家方向）`ChannelInitializer` 的包装器。
 *
 * 与后端 [HZLChannelInitializer] 不同，这里的 handler 分两类放置：
 * - **before**：挂到 Velocity 的 `"handler"` 之前（inbound 登录链路）；
 * - **after**：挂到 pipeline 末尾（outbound，例如 login success 重写）。
 *
 * 通过 [install] 自举：内部完成「读取 server initializer 原子引用 → 用自身包裹原
 * initializer → 写回」，调用方只需一行 [install] 即可完成注入。已绑定 listener 的既有
 * endpoint 通过 [retrofitExistingEndpoints] 兜底回注。
 *
 * @HZL-COMPAT[26.4]
 * 升级 Velocity 时必须核对客户端 pipeline 中 `"handler"` 的名字与位置，以及
 * serverChannelInitializer 字段名 / 持有器类型；登录包拦截依赖本初始化器在 handler 之前注入。
 */
class HZLServerChannelInitializer(
    private val original: ChannelInitializer<Channel>,
    private val cm: ConnectionManager,
) : ChannelInitializer<Channel>() {

    private data class Entry(
        val name: String,
        val factory: (Channel) -> ChannelHandler?,
    )

    private val beforeHandlers = CopyOnWriteArrayList<Entry>()
    private val afterHandlers = CopyOnWriteArrayList<Entry>()

    @Volatile
    private var deferLoginHandlerUntilActive: Boolean = false

    /**
     * 设置是否将 [LOGIN_HANDLER_NAME] 的插入延迟到 `channelActive` 时（仍位于 `"handler"` 之前）。
     *
     * 用于与 Raknetify2 等会在连接初始化阶段向 `"handler"` 前插入 handler 的插件兼容：
     * 延迟后 HZL 登录处理器会位于这些插件之后，确保它们能先看到 `EncryptionResponsePacket`。
     * 可在运行期切换，仅影响之后新建的连接；已建立的连接不会被回改。
     */
    fun setDeferLoginHandlerUntilActive(enabled: Boolean) {
        deferLoginHandlerUntilActive = enabled
    }

    /** 等价于 [setDeferLoginHandlerUntilActive]`(true)`，供测试/内部调用。 */
    fun deferLoginHandlerUntilActive() {
        setDeferLoginHandlerUntilActive(true)
    }

    /** 注册一个挂在 `"handler"` 之前的 handler 工厂；factory 返回 null 表示跳过当前连接。 */
    fun registerBefore(name: String, factory: (Channel) -> ChannelHandler?) {
        beforeHandlers.removeIf { it.name == name }
        beforeHandlers.add(Entry(name, factory))
    }

    /** 卸载指定名称的前置 handler 工厂。名称不存在时不做任何事。 */
    fun unregisterBefore(name: String) {
        beforeHandlers.removeIf { it.name == name }
    }

    /** 注册一个挂在 pipeline 末尾的 handler 工厂；factory 返回 null 表示跳过当前连接。 */
    fun registerAfter(name: String, factory: (Channel) -> ChannelHandler?) {
        afterHandlers.removeIf { it.name == name }
        afterHandlers.add(Entry(name, factory))
    }

    override fun initChannel(ch: Channel) {
        INIT_CHANNEL_METHOD.invoke(original, ch)
        injectInto(ch)
    }

    /** 向一条已初始化的客户端连接注入 before/after handler。 */
    fun injectInto(channel: Channel) {
        val pipeline = channel.pipeline()

        if (pipeline.get("handler") != null) {
            if (deferLoginHandlerUntilActive) {
                installDeferredLoginHandlerInstaller(channel)
            }
            beforeHandlers.forEach { entry ->
                if (deferLoginHandlerUntilActive && entry.name == LOGIN_HANDLER_NAME) return@forEach
                if (pipeline.names().contains(entry.name)) return@forEach
                val handler = entry.factory(channel) ?: return@forEach
                runCatching {
                    pipeline.addBefore("handler", entry.name, handler)
                }.onFailure { throwable ->
                    warn { "[HZLServerChannelInitializer] 前置 handler '${entry.name}' 挂载失败：${throwable.message}" }
                }
            }
        }

        afterHandlers.forEach { entry ->
            if (pipeline.names().contains(entry.name)) return@forEach
            val handler = entry.factory(channel) ?: return@forEach
            runCatching {
                pipeline.addLast(entry.name, handler)
            }.onFailure { throwable ->
                warn { "[HZLServerChannelInitializer] 后置 handler '${entry.name}' 挂载失败：${throwable.message}" }
            }
        }
    }

    private fun installDeferredLoginHandlerInstaller(channel: Channel) {
        val pipeline = channel.pipeline()
        if (pipeline.names().contains(DEFERRED_LOGIN_INSTALLER_NAME)) return
        runCatching {
            pipeline.addBefore("handler", DEFERRED_LOGIN_INSTALLER_NAME, DeferredLoginHandlerInstaller())
        }.onFailure { throwable ->
            warn { "[HZLServerChannelInitializer] 延迟登录处理器安装器挂载失败：${throwable.message}" }
        }
    }

    /**
     * 在连接激活（或首个入站包兜底）时把 [LOGIN_HANDLER_NAME] 插入 `"handler"` 之前。
     *
     * 此时 Raknetify2 等插件已在初始化阶段完成 `"handler"` 前的 handler 挂载，
     * 因此 HZL 登录处理器会自然排在其后。
     */
    private inner class DeferredLoginHandlerInstaller : ChannelInboundHandlerAdapter() {
        private var installed = false

        override fun channelActive(ctx: ChannelHandlerContext) {
            installIfNeeded(ctx.channel())
            super.channelActive(ctx)
        }

        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            installIfNeeded(ctx.channel())
            super.channelRead(ctx, msg)
        }

        private fun installIfNeeded(target: Channel) {
            if (installed) return
            installed = true
            installLoginHandler(target)
        }
    }

    private fun installLoginHandler(channel: Channel) {
        val pipeline = channel.pipeline()
        if (pipeline.get("handler") == null || pipeline.get(LOGIN_HANDLER_NAME) != null) return
        val entry = beforeHandlers.firstOrNull { it.name == LOGIN_HANDLER_NAME } ?: run {
            warn { "[HZLServerChannelInitializer] 延迟挂载登录处理器失败：未注册 $LOGIN_HANDLER_NAME 工厂" }
            return
        }
        val handler = try {
            entry.factory(channel)
        } catch (throwable: Throwable) {
            warn { "[HZLServerChannelInitializer] 创建延迟登录处理器失败：${throwable.message}" }
            return
        }
        if (handler == null) {
            warn { "[HZLServerChannelInitializer] 延迟登录处理器工厂返回 null，跳过挂载：channel=${channel.id().asShortText()}" }
            return
        }
        runCatching {
            pipeline.addBefore("handler", LOGIN_HANDLER_NAME, handler)
        }.onFailure { throwable ->
            warn { "[HZLServerChannelInitializer] 延迟挂载登录处理器失败：${throwable.message}" }
        }
    }

    /** 为已绑定 listener 的既有 endpoint 补装 accept 适配器。 */
    fun retrofitExistingEndpoints() {
        endpoints.values().forEach { endpoint ->
            endpoint.channel.eventLoop().execute { injectToEndpoint(endpoint.channel) }
        }
    }

    private fun injectToEndpoint(channel: Channel) {
        if (channel.pipeline().names().contains(SERVER_INJECTED_PIPELINE_NAME)) return
        channel.pipeline().addFirst(SERVER_INJECTED_PIPELINE_NAME, object : SeverChannelAcceptAdapter() {
            override fun init(channel: Channel) = injectInto(channel)
        })
    }

    private val endpoints: Multimap<InetSocketAddress, Endpoint> by lazy {
        VelocityInternalAccess.getEndpoints(cm)
    }

    companion object {
        const val LOGIN_HANDLER_NAME: String = "h2l_login_handler"
        private const val DEFERRED_LOGIN_INSTALLER_NAME = "h2l_deferred_login_installer"
        private const val SERVER_INJECTED_PIPELINE_NAME = "s_init_h2l"

        private val INIT_CHANNEL_METHOD: Method =
            ChannelInitializer::class.java.getDeclaredMethod("initChannel", Channel::class.java)
                .also { it.isAccessible = true }

        /**
         * 自举安装：接管 Velocity 的 server initializer，并用自身包裹原实现。
         *
         * - 若已安装过则直接返回已有实例，避免重复包裹。
         */
        fun install(cm: ConnectionManager): HZLServerChannelInitializer {
            val initializerHolder =
                FuzzyLookup.fieldByNames(ConnectionManager::class.java, "serverChannelInitializer").get(cm)
            val getMethod = initializerHolder.javaClass.getMethod("get")
            val setMethod = initializerHolder.javaClass.getMethod("set", ChannelInitializer::class.java)

            val old = getMethod.invoke(initializerHolder) as ChannelInitializer<Channel>
            if (old is HZLServerChannelInitializer) {
                return old
            }

            val wrapped = HZLServerChannelInitializer(old, cm)
            setMethod.invoke(initializerHolder, wrapped)
            return wrapped
        }
    }
}
