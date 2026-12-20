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

import icu.h2l.api.HyperZoneApi
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.net.BackendChannelHandlerRegistry
import icu.h2l.api.net.ClientChannelHandlerRegistry
import icu.h2l.api.net.HyperZoneNet
import io.mockk.every
import io.mockk.mockk
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class CompatRaknetSubModuleTest {
    @TempDir
    lateinit var tempDir: Path

    private lateinit var messages: RecordingMessageService

    @BeforeEach
    fun setUp() {
        messages = RecordingMessageService()
        messages.bind()
    }

    @Test
    fun `register exposes compat pipeline handler and seeds config`() {
        var registeredName: String? = null
        var registeredFactory: ((Channel) -> ChannelHandler)? = null
        var deferred: Boolean? = null
        val clientRegistry = object : ClientChannelHandlerRegistry {
            override fun register(name: String, factory: (Channel) -> ChannelHandler) {
                registeredName = name
                registeredFactory = factory
            }

            override fun unregister(name: String) = Unit

            override fun deferLoginHandlerUntilActive(enabled: Boolean) {
                deferred = enabled
            }
        }
        val net = object : HyperZoneNet {
            override val backendChannelHandlers: BackendChannelHandlerRegistry =
                mockk(relaxed = true)
            override val clientChannelHandlers: ClientChannelHandlerRegistry = clientRegistry
        }
        val api = mockk<HyperZoneApi>(relaxed = true)
        every { api.dataDirectory } returns tempDir
        every { api.net } returns net

        CompatRaknetSubModule().register(api)

        assertEquals(CompatRaknetSubModule.HANDLER_NAME, registeredName)
        assertEquals(true, deferred, "module must request deferred login handler placement by default")
        val handler = registeredFactory?.invoke(mockk<Channel>(relaxed = true))
        assertTrue(handler is RaknetPipelineCompatHandler)
        assertTrue(Files.exists(tempDir.resolve("compat-raknet.toml")))
        assertTrue(Files.exists(tempDir.resolve("config-comments/compat-raknet/en_us.toml")))
        assertTrue(Files.exists(tempDir.resolve("config-comments/compat-raknet/zh_cn.toml")))
        assertNotNull(HZLConfigRegistry.get("compat-raknet"))
        assertTrue(messages.reloadCount >= 1)
    }

    @Test
    fun `defer-login-handler false disables deferred placement`() {
        Files.writeString(
            tempDir.resolve("compat-raknet.toml"),
            """
            enabled=true
            defer-login-handler=false
            debug=true
            """.trimIndent(),
        )
        var deferred: Boolean? = null
        val clientRegistry = object : ClientChannelHandlerRegistry {
            override fun register(name: String, factory: (Channel) -> ChannelHandler) = Unit
            override fun unregister(name: String) = Unit
            override fun deferLoginHandlerUntilActive(enabled: Boolean) {
                deferred = enabled
            }
        }
        val net = object : HyperZoneNet {
            override val backendChannelHandlers: BackendChannelHandlerRegistry = mockk(relaxed = true)
            override val clientChannelHandlers: ClientChannelHandlerRegistry = clientRegistry
        }
        val api = mockk<HyperZoneApi>(relaxed = true)
        every { api.dataDirectory } returns tempDir
        every { api.net } returns net

        CompatRaknetSubModule().register(api)

        assertEquals(false, deferred)
    }

    @Test
    fun `config reload updates deferred placement at runtime`() {
        var deferred: Boolean? = null
        val clientRegistry = object : ClientChannelHandlerRegistry {
            override fun register(name: String, factory: (Channel) -> ChannelHandler) = Unit
            override fun unregister(name: String) = Unit
            override fun deferLoginHandlerUntilActive(enabled: Boolean) {
                deferred = enabled
            }
        }
        val net = object : HyperZoneNet {
            override val backendChannelHandlers: BackendChannelHandlerRegistry = mockk(relaxed = true)
            override val clientChannelHandlers: ClientChannelHandlerRegistry = clientRegistry
        }
        val api = mockk<HyperZoneApi>(relaxed = true)
        every { api.dataDirectory } returns tempDir
        every { api.net } returns net

        CompatRaknetSubModule().register(api)
        assertEquals(true, deferred)

        Files.writeString(
            tempDir.resolve("compat-raknet.toml"),
            """
            enabled=true
            defer-login-handler=false
            debug=false
            """.trimIndent(),
        )
        HZLConfigRegistry.get("compat-raknet")?.reload()

        assertEquals(false, deferred)
    }
}
