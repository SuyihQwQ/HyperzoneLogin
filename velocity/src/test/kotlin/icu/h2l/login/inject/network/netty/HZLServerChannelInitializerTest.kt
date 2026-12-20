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

import com.velocitypowered.proxy.network.ConnectionManager
import io.mockk.mockk
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.embedded.EmbeddedChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HZLServerChannelInitializerTest {
    private fun fakeHandler() = object : ChannelInboundHandlerAdapter() {
        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            ctx.fireChannelRead(msg)
        }
    }

    private fun newInitializer(): HZLServerChannelInitializer {
        return HZLServerChannelInitializer(
            mockk<ChannelInitializer<Channel>>(relaxed = true),
            mockk<ConnectionManager>(relaxed = true),
        )
    }

    private fun baseChannel(): EmbeddedChannel {
        val channel = EmbeddedChannel()
        channel.pipeline().addLast("handler", fakeHandler())
        return channel
    }

    private fun addRaknetifyListener(channel: EmbeddedChannel, name: String = "raknetify-velocity-event-listener") {
        channel.pipeline().addBefore("handler", name, fakeHandler())
    }

    @Test
    fun `deferred mode inserts login handler after raknetify listener on channelActive`() {
        val initializer = newInitializer()
        initializer.registerBefore(HZLServerChannelInitializer.LOGIN_HANDLER_NAME) { fakeHandler() }
        initializer.deferLoginHandlerUntilActive()
        val channel = baseChannel()

        // 模拟 Raknetify2 在 HZL initializer 执行完之后才挂载自己的监听器。
        initializer.injectInto(channel)
        addRaknetifyListener(channel)

        assertNull(channel.pipeline().get(HZLServerChannelInitializer.LOGIN_HANDLER_NAME))
        channel.pipeline().fireChannelActive()

        val names = channel.pipeline().names()
        val raknetifyIndex = names.indexOf("raknetify-velocity-event-listener")
        val hzlIndex = names.indexOf(HZLServerChannelInitializer.LOGIN_HANDLER_NAME)
        assertTrue(raknetifyIndex >= 0)
        assertTrue(hzlIndex > raknetifyIndex, "deferred HZL login handler must run after Raknetify2 listener")
        assertTrue(hzlIndex < names.indexOf("handler"))
        channel.finishAndReleaseAll()
    }

    @Test
    fun `default mode keeps login handler inserted during initialization`() {
        val initializer = newInitializer()
        initializer.registerBefore(HZLServerChannelInitializer.LOGIN_HANDLER_NAME) { fakeHandler() }
        val channel = baseChannel()

        initializer.injectInto(channel)
        addRaknetifyListener(channel)

        val names = channel.pipeline().names()
        assertNotNull(channel.pipeline().get(HZLServerChannelInitializer.LOGIN_HANDLER_NAME))
        assertTrue(
            names.indexOf(HZLServerChannelInitializer.LOGIN_HANDLER_NAME) <
                names.indexOf("raknetify-velocity-event-listener"),
        )
        channel.finishAndReleaseAll()
    }

    @Test
    fun `deferred mode is idempotent across repeated injectInto calls`() {
        val initializer = newInitializer()
        initializer.registerBefore(HZLServerChannelInitializer.LOGIN_HANDLER_NAME) { fakeHandler() }
        initializer.deferLoginHandlerUntilActive()
        val channel = baseChannel()

        initializer.injectInto(channel)
        initializer.injectInto(channel)
        addRaknetifyListener(channel)
        channel.pipeline().fireChannelActive()
        channel.pipeline().fireChannelActive()

        val names = channel.pipeline().names()
        assertEquals(1, names.count { it == HZLServerChannelInitializer.LOGIN_HANDLER_NAME })
        assertEquals(1, names.count { it == "h2l_deferred_login_installer" })
        channel.finishAndReleaseAll()
    }

    @Test
    fun `deferred placement can be disabled before channel init`() {
        val initializer = newInitializer()
        initializer.registerBefore(HZLServerChannelInitializer.LOGIN_HANDLER_NAME) { fakeHandler() }
        initializer.setDeferLoginHandlerUntilActive(true)
        initializer.setDeferLoginHandlerUntilActive(false)
        val channel = baseChannel()

        initializer.injectInto(channel)
        addRaknetifyListener(channel)

        val names = channel.pipeline().names()
        assertNotNull(channel.pipeline().get(HZLServerChannelInitializer.LOGIN_HANDLER_NAME))
        assertTrue(
            names.indexOf(HZLServerChannelInitializer.LOGIN_HANDLER_NAME) <
                names.indexOf("raknetify-velocity-event-listener"),
        )
        channel.finishAndReleaseAll()
    }

    @Test
    fun `deferred installer also works when first event is channelRead`() {
        val initializer = newInitializer()
        initializer.registerBefore(HZLServerChannelInitializer.LOGIN_HANDLER_NAME) { fakeHandler() }
        initializer.deferLoginHandlerUntilActive()
        val channel = baseChannel()
        initializer.injectInto(channel)
        addRaknetifyListener(channel)

        channel.writeInbound("first-packet")

        val names = channel.pipeline().names()
        assertTrue(
            names.indexOf(HZLServerChannelInitializer.LOGIN_HANDLER_NAME) >
                names.indexOf("raknetify-velocity-event-listener"),
        )
        channel.finishAndReleaseAll()
    }
}
