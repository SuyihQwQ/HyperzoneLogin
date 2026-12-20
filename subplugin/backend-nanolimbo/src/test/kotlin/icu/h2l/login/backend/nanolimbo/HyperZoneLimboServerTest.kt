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

package icu.h2l.login.backend.nanolimbo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ua.nanit.limbo.server.HyperZoneLimboServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path

class HyperZoneLimboServerTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `starts and stops embedded NanoLimbo server`() {
        Files.writeString(tempDir.resolve("settings.yml"), testSettings())
        Files.writeString(tempDir.resolve("forwarding.secret"), "test-secret\n")

        val server = HyperZoneLimboServer(tempDir)
        try {
            server.start()
            assertTrue(server.isRunning())
            assertEquals("1.16.0", server.limboVersion())
            assertEquals(100, server.maxPlayers())
            assertEquals("NIO", server.transportTypeName())
            assertTrue(server.connectionSnapshots().isEmpty())

            val address = server.boundAddress() as InetSocketAddress
            assertEquals("127.0.0.1", address.address.hostAddress)
            assertTrue(address.port > 0)
        } finally {
            server.stop()
        }

        assertFalse(server.isRunning())
    }

    @Test
    fun `restart reloads settings and rebinds`() {
        Files.writeString(tempDir.resolve("settings.yml"), testSettings())
        Files.writeString(tempDir.resolve("forwarding.secret"), "test-secret\n")

        val server = HyperZoneLimboServer(tempDir)
        try {
            server.start()
            val firstPort = (server.boundAddress() as InetSocketAddress).port
            server.restart()
            assertTrue(server.isRunning())
            val secondPort = (server.boundAddress() as InetSocketAddress).port
            assertTrue(secondPort > 0)
            assertTrue(firstPort > 0)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `bundled default settings start embedded server`() {
        val resource = requireNotNull(javaClass.classLoader.getResourceAsStream("settings.yml")) {
            "bundled settings.yml not found"
        }
        resource.use { input ->
            Files.copy(input, tempDir.resolve("settings.yml"))
        }
        // 默认配置绑定 127.0.0.1:30066；测试改用随机端口，避免与本机运行中的 limbo 冲突。
        val text = Files.readString(tempDir.resolve("settings.yml"))
            .replace("port: 30066", "port: 0")
        Files.writeString(tempDir.resolve("settings.yml"), text)
        Files.writeString(tempDir.resolve("forwarding.secret"), "test-secret\n")

        val server = HyperZoneLimboServer(tempDir)
        try {
            server.start()
            assertTrue(server.isRunning())
            assertEquals("NIO", server.transportTypeName())
            val address = server.boundAddress() as InetSocketAddress
            assertEquals("127.0.0.1", address.address.hostAddress)
            assertTrue(address.port > 0)
        } finally {
            server.stop()
        }
    }

    private fun testSettings(): String = """
        bind:
          ip: "127.0.0.1"
          port: 0
        maxPlayers: 100
        ping:
          description: "Test"
          version: "Test"
          protocol: -1
        dimension: THE_END
        playerList:
          enable: true
          username: "NanoLimbo"
        gameMode: 3
        secureProfile: false
        brandName:
          enable: false
        joinMessage:
          enable: false
        bossBar:
          enable: false
        title:
          enable: false
        headerAndFooter:
          enable: false
        infoForwarding:
          type: MODERN
          secret: '@forwarding.secret'
        netty:
          transportType: NIO
    """.trimIndent() + "\n"
}
