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

package icu.h2l.login.auth.online.manager

import com.velocitypowered.api.event.EventManager
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.log.HyperZoneLogApi
import icu.h2l.api.log.HyperZoneLogger
import icu.h2l.login.auth.online.events.EntryRegisterEvent
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

class EntryConfigManagerTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `loads generated entry configs without schema check warnings`() {
        val warns = mutableListOf<String>()
        HyperZoneLogApi.registerLogger(object : HyperZoneLogger {
            override fun info(message: String) = Unit
            override fun debug(message: String) = Unit
            override fun warn(message: String) { warns.add(message) }
            override fun error(message: String, throwable: Throwable?) = Unit
        })

        val eventManager = mockk<EventManager>(relaxed = true)
        every { eventManager.fire(any<EntryRegisterEvent>()) } returns CompletableFuture.completedFuture(null)
        val proxy = mockk<ProxyServer>(relaxed = true)
        every { proxy.eventManager } returns eventManager

        val manager = EntryConfigManager(tempDir, proxy)
        manager.loadAllConfigs()

        val configs = manager.getAllConfigs()
        assertTrue(configs.isNotEmpty())
        assertNotNull(manager.getConfigById("mojang"))
        assertFalse(
            warns.any { it.contains("schema 失败") || it.contains("无法解析配置文件") },
            "unexpected schema warnings: $warns"
        )
    }
}
