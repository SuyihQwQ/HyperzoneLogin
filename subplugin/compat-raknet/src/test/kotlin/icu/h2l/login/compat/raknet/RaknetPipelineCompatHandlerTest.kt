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

import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.embedded.EmbeddedChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RaknetPipelineCompatHandlerTest {
    private fun recordingHandler(order: MutableList<String>) = object : ChannelInboundHandlerAdapter() {
        override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            order += "read"
            ctx.fireChannelRead(msg)
        }
    }

    private fun channelWith(vararg entries: Pair<String, ChannelHandler>): EmbeddedChannel {
        val channel = EmbeddedChannel()
        entries.forEach { (name, handler) ->
            channel.pipeline().addLast(name, handler)
        }
        channel.pipeline().fireChannelActive()
        return channel
    }

    @Test
    fun `does not warn when raknetify listener runs before hzl login handler`() {
        val warnings = mutableListOf<String>()
        val infos = mutableListOf<String>()
        val channel = channelWith(
            "hzl_compat_raknet_pipeline" to RaknetPipelineCompatHandler(
                debugEnabled = { true },
                warnSink = warnings::add,
                infoSink = infos::add,
            ),
            RaknetPipelineCompatHandler.RAKNETIFY_LISTENER_NAME to recordingHandler(mutableListOf()),
            RaknetPipelineCompatHandler.HZL_LOGIN_HANDLER to recordingHandler(mutableListOf()),
            "handler" to recordingHandler(mutableListOf()),
        )

        assertTrue(warnings.isEmpty())
        assertTrue(infos.single().contains("pipeline 顺序正确"))
        channel.finishAndReleaseAll()
    }

    @Test
    fun `warns when hzl login handler still precedes raknetify listener`() {
        val warnings = mutableListOf<String>()
        val channel = channelWith(
            RaknetPipelineCompatHandler.HZL_LOGIN_HANDLER to recordingHandler(mutableListOf()),
            "hzl_compat_raknet_pipeline" to RaknetPipelineCompatHandler(
                debugEnabled = { false },
                warnSink = warnings::add,
                infoSink = { },
            ),
            RaknetPipelineCompatHandler.RAKNETIFY_LISTENER_NAME to recordingHandler(mutableListOf()),
            "handler" to recordingHandler(mutableListOf()),
        )

        assertEquals(1, warnings.size)
        assertTrue(warnings.single().contains("位于"))
        channel.finishAndReleaseAll()
    }

    @Test
    fun `does nothing when raknetify listener is absent`() {
        val warnings = mutableListOf<String>()
        val infos = mutableListOf<String>()
        val channel = channelWith(
            "hzl_compat_raknet_pipeline" to RaknetPipelineCompatHandler(
                debugEnabled = { true },
                warnSink = warnings::add,
                infoSink = infos::add,
            ),
            RaknetPipelineCompatHandler.HZL_LOGIN_HANDLER to recordingHandler(mutableListOf()),
            "handler" to recordingHandler(mutableListOf()),
        )

        assertTrue(warnings.isEmpty())
        assertTrue(infos.isEmpty())
        channel.writeInbound("packet")
        channel.finishAndReleaseAll()
    }

    @Test
    fun `does nothing when disabled`() {
        val warnings = mutableListOf<String>()
        val infos = mutableListOf<String>()
        val channel = channelWith(
            RaknetPipelineCompatHandler.HZL_LOGIN_HANDLER to recordingHandler(mutableListOf()),
            "hzl_compat_raknet_pipeline" to RaknetPipelineCompatHandler(
                enabled = { false },
                debugEnabled = { true },
                warnSink = warnings::add,
                infoSink = infos::add,
            ),
            RaknetPipelineCompatHandler.RAKNETIFY_LISTENER_NAME to recordingHandler(mutableListOf()),
            "handler" to recordingHandler(mutableListOf()),
        )

        assertTrue(warnings.isEmpty())
        assertTrue(infos.isEmpty())
        channel.finishAndReleaseAll()
    }

    @Test
    fun `does nothing when hzl login handler is absent`() {
        val warnings = mutableListOf<String>()
        val channel = channelWith(
            "hzl_compat_raknet_pipeline" to RaknetPipelineCompatHandler(
                warnSink = warnings::add,
                infoSink = { },
            ),
            RaknetPipelineCompatHandler.RAKNETIFY_LISTENER_NAME to recordingHandler(mutableListOf()),
            "handler" to recordingHandler(mutableListOf()),
        )

        assertTrue(warnings.isEmpty())
        channel.writeInbound("packet")
        channel.finishAndReleaseAll()
    }
}
