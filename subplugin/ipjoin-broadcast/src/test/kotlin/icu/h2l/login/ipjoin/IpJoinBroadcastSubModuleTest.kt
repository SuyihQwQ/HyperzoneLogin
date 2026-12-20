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

package icu.h2l.login.ipjoin

import com.velocitypowered.api.event.EventManager
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.config.HZLConfigRegistry
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.util.ConfigCommentTranslator
import icu.h2l.api.util.ConfigCommentTranslatorProvider
import icu.h2l.login.ipjoin.config.IpJoinBroadcastConfigLoader
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.netty.channel.Channel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class IpJoinBroadcastSubModuleTest {
    @TempDir
    lateinit var tempDir: Path

    private lateinit var messages: RecordingMessageService
    private lateinit var api: HyperZoneApi
    private lateinit var eventManager: EventManager

    @BeforeEach
    fun setUp() {
        messages = RecordingMessageService()
        messages.bind()
        eventManager = mockk(relaxed = true)
        val proxy = mockk<ProxyServer>(relaxed = true)
        every { proxy.eventManager } returns eventManager
        api = mockk(relaxed = true)
        every { api.dataDirectory } returns tempDir
        every { api.proxy } returns proxy
        every { api.hyperZonePlayers } returns fakeAccessor()
    }

    @Test
    fun `register seeds config messages comments and registers listener`() {
        IpJoinBroadcastSubModule().register(api)

        assertTrue(Files.exists(tempDir.resolve("ipjoin-broadcast.toml")))
        assertTrue(Files.exists(tempDir.resolve("messages/ipjoin-broadcast/zh_cn.toml")))
        assertTrue(Files.exists(tempDir.resolve("messages/ipjoin-broadcast/en_us.toml")))
        assertTrue(Files.exists(tempDir.resolve("config-comments/ipjoin-broadcast/zh_cn.toml")))
        assertTrue(Files.exists(tempDir.resolve("config-comments/ipjoin-broadcast/en_us.toml")))
        assertNotNull(HZLConfigRegistry.get("ipjoin-broadcast"))
        assertTrue(messages.reloadCount >= 1)
        verify(exactly = 2) { eventManager.register(api, any()) }

        val config = IpJoinBroadcastConfigLoader.getConfig()
        assertEquals(86_400L, config.cache.ttlSeconds)
        assertEquals("{region}", config.location.format)
        assertEquals(mapOf("region" to "region"), config.location.fields)

        val content = Files.readString(tempDir.resolve("ipjoin-broadcast.toml"))
        assertTrue(content.contains("ttl-seconds = 86400"), content)
        assertTrue(content.contains("[location.fields]"), content)
        assertTrue(content.contains("region = \"region\""), content)
    }

    @Test
    fun `config comments use translator output`() {
        val translator = object : ConfigCommentTranslator {
            override fun translate(key: String): String = "T($key)"

            override fun reload() = Unit
        }
        ConfigCommentTranslatorProvider.bind(translator)
        try {
            IpJoinBroadcastSubModule().register(api)

            val content = Files.readString(tempDir.resolve("ipjoin-broadcast.toml"))
            assertTrue(content.contains("# T(config.ipjoin.cache)"), content)
            assertTrue(content.contains("# T(config.ipjoin.cache.ttl-seconds)"), content)
            assertTrue(content.contains("# T(config.ipjoin.location)"), content)
            assertTrue(content.contains("# T(config.ipjoin.location.format)"), content)
            assertTrue(content.contains("# T(config.ipjoin.location.fields)"), content)
        } finally {
            ConfigCommentTranslatorProvider.clear()
        }
    }

    @Test
    fun `config reload refreshes runtime config`() {
        IpJoinBroadcastSubModule().register(api)
        Files.writeString(
            tempDir.resolve("ipjoin-broadcast.toml"),
            """
            [cache]
            ttl-seconds = 60

            [location]
            format = "{province}"
            [location.fields]
            province = "province"
            """.trimIndent(),
        )

        HZLConfigRegistry.get("ipjoin-broadcast")!!.reload()

        val config = IpJoinBroadcastConfigLoader.getConfig()
        assertEquals(60L, config.cache.ttlSeconds)
        assertEquals("{province}", config.location.format)
        assertEquals(mapOf("province" to "province"), config.location.fields)
    }

    private fun fakeAccessor(): HyperZonePlayerAccessor {
        return object : HyperZonePlayerAccessor {
            override fun create(
                channel: Channel,
                loginName: String,
                loginUuid: UUID?,
                isOnline: Boolean,
            ): HyperZonePlayer = error("unused")

            override fun getByPlayer(player: Player): HyperZonePlayer = error("unused")

            override fun getByChannel(channel: Channel): HyperZonePlayer = error("unused")
        }
    }
}
