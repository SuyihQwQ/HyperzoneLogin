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

package icu.h2l.login.message

import com.velocitypowered.api.proxy.Player
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.login.config.MessagesConfig
import io.mockk.every
import io.mockk.mockk
import net.kyori.adventure.text.logger.slf4j.ComponentLogger
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

class MessageServiceTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `normalizes short and hyphenated locale keys`() {
        val service = newService()

        assertEquals("en_us", service.normalizeLocaleKey("en"))
        assertEquals("zh_cn", service.normalizeLocaleKey("zh-CN"))
    }

    @Test
    fun `copies bundled locale files on load`() {
        val service = newService()

        service.load(MessagesConfig())

        assertTrue(Files.exists(tempDir.resolve("messages/en_us.toml")))
        assertTrue(Files.exists(tempDir.resolve("messages/zh_cn.toml")))
    }

    @Test
    fun `falls back to english when configured locale misses a key`() {
        val service = newService()
        service.load(MessagesConfig())

        Files.writeString(
            tempDir.resolve("messages/zh_cn.toml"),
            "[common]\n",
            StandardCharsets.UTF_8
        )

        service.load(MessagesConfig())

        assertEquals(
            "<red>This command can only be used by players.</red>",
            service.resolveTemplate("zh_cn", MessageKeys.Common.ONLY_PLAYER)
        )
    }


    @Test
    fun `regenerateBundledLocales fills missing keys while preserving custom values`() {
        val service = newService()
        service.load(MessagesConfig())
        Files.writeString(
            tempDir.resolve("messages/zh_cn.toml"),
            "[hzl]\nreloaded = \"<green>自定义重载完成</green>\"\n",
            StandardCharsets.UTF_8,
        )

        val updated = service.regenerateBundledLocales()

        assertEquals(1, updated)
        assertEquals(
            "<green>自定义重载完成</green>",
            service.resolveTemplate("zh_cn", MessageKeys.HzlCommand.RELOADED),
        )
        assertEquals(
            "<green>已重新生成 <count> 个配置文件（保留旧值、删除多余项、补齐缺失默认值）。</green>",
            service.resolveTemplate("zh_cn", MessageKeys.HzlCommand.CONFIG_REGENERATED),
        )
    }

    @Test
    fun `migrates legacy message conf files`() {
        val service = newService()
        Files.createDirectories(tempDir.resolve("messages"))
        Files.writeString(
            tempDir.resolve("messages/zh_cn.conf"),
            """
            hzl {
                command {
                    test = "旧版文案 <name>"
                }
            }
            """.trimIndent(),
            StandardCharsets.UTF_8,
        )

        service.load(MessagesConfig())

        assertTrue(Files.exists(tempDir.resolve("messages/zh_cn.toml")))
        assertTrue(Files.exists(tempDir.resolve("messages/zh_cn.conf.bak")))
        assertEquals(
            "旧版文案 <name>",
            service.resolveTemplate("zh_cn", "hzl.command.test"),
        )
    }

    @Test
    fun `waiting area prompts explain safety and next steps in both locales`() {
        val service = newService()
        service.load(MessagesConfig())

        for (locale in listOf("zh_cn", "en_us")) {
            val enter = service.resolveTemplate(locale, MessageKeys.Player.ENTER_WAITING_AREA)
            assertTrue(enter.contains("认证等待区") || enter.contains("authentication waiting area"), enter)
            assertTrue(enter.contains("存档") || enter.contains("data"), enter)
            assertTrue(enter.contains("<next-step>"), enter)
            assertTrue(!enter.contains("/bindcode"), "generic waiting-area prompt must not be bind-only: $enter")

            val pending = service.resolveTemplate(locale, MessageKeys.Player.WAITING_AREA_NEXT_AUTH_PENDING)
            assertTrue(pending.contains("/login") && pending.contains("/register") && pending.contains("/hzl re"), pending)

            val timeout = service.resolveTemplate(locale, MessageKeys.Player.WAITING_AREA_NEXT_AUTH_TIMEOUT)
            assertTrue(timeout.contains("超时") || timeout.contains("timed out"), timeout)
            assertTrue(timeout.contains("/hzl re"), timeout)

            val failed = service.resolveTemplate(locale, MessageKeys.Player.WAITING_AREA_NEXT_AUTH_FAILED)
            assertTrue(failed.contains("/login") || failed.contains("/register"), failed)

            val unboundNext = service.resolveTemplate(locale, MessageKeys.Player.WAITING_AREA_NEXT_UNBOUND)
            assertTrue(unboundNext.contains("/rename") && unboundNext.contains("/bindcode use"), unboundNext)

            val verified = service.resolveTemplate(locale, MessageKeys.Player.WAITING_AREA_NEXT_VERIFIED)
            assertTrue(verified.contains("进入服务器") || verified.contains("Entering the server"), verified)

            val allowed = service.resolveTemplate(locale, MessageKeys.Chat.ONLY_ALLOWED_COMMANDS)
            assertTrue(allowed.contains("/hzl re"), allowed)

            val unbound = service.resolveTemplate(locale, MessageKeys.Player.VERIFIED_UNBOUND)
            assertTrue(
                unbound.contains("/rename") &&
                    unbound.contains("/bindcode generate") &&
                    unbound.contains("/bindcode use"),
                unbound,
            )

            val chat = service.resolveTemplate(locale, MessageKeys.Chat.MUST_VERIFY_BEFORE_CHAT)
            assertTrue(chat.contains("认证等待区") || chat.contains("waiting area"), chat)

            val exit = service.resolveTemplate(locale, MessageKeys.Exit.STILL_IN_WAITING_AREA)
            assertTrue(exit.contains("无需") || exit.contains("no need"), exit)
        }
    }

    @Test
    fun `waiting area prompts render as valid MiniMessage`() {
        val service = newService()
        service.load(MessagesConfig())

        service.render(
            MessageKeys.Player.ENTER_WAITING_AREA,
            HyperZoneMessagePlaceholder.component("next-step", Component.text("next")),
        )
        service.render(MessageKeys.Player.WAITING_AREA_NEXT_AUTH_PENDING)
        service.render(MessageKeys.Player.WAITING_AREA_NEXT_AUTH_TIMEOUT)
        service.render(MessageKeys.Player.WAITING_AREA_NEXT_AUTH_FAILED)
        service.render(MessageKeys.Player.WAITING_AREA_NEXT_UNBOUND)
        service.render(MessageKeys.Player.WAITING_AREA_NEXT_VERIFIED)
        service.render(MessageKeys.Player.VERIFIED_UNBOUND)
        service.render(MessageKeys.Player.INGAME_PROFILE_CONFLICT, HyperZoneMessagePlaceholder.text("reason", "test"))
        service.render(MessageKeys.Player.PROFILE_CONFLICT_SELF)
        service.render(MessageKeys.Player.PROFILE_CONFLICT_OTHER)
        service.render(MessageKeys.Chat.MUST_VERIFY_BEFORE_CHAT)
        service.render(MessageKeys.Chat.ONLY_ALLOWED_COMMANDS)
        service.render(MessageKeys.BindCode.USE_NO_CREDENTIALS)
        service.render(MessageKeys.BindCode.GENERATED_HEADER)
        service.render(MessageKeys.BindCode.GENERATED_FOOTER, HyperZoneMessagePlaceholder.text("profile_name", "test"))
        service.render(MessageKeys.BindCode.EXISTING_HEADER)
        service.render(MessageKeys.BindCode.EXISTING_FOOTER, HyperZoneMessagePlaceholder.text("profile_name", "test"))
        service.render(MessageKeys.Rename.CREATE_BLOCKED, HyperZoneMessagePlaceholder.text("reason", "test"))
        service.render(MessageKeys.Rename.LINK_REQUIRED, HyperZoneMessagePlaceholder.text("reason", "test"))
        service.render(MessageKeys.Exit.STILL_IN_WAITING_AREA)
    }

    @Test
    fun `does not use velocity default en_us locale before client settings arrive`() {
        val service = newService()
        service.load(MessagesConfig())
        val player = mockk<Player>(relaxed = true)
        every { player.hasSentPlayerSettings() } returns false
        every { player.getEffectiveLocale() } returns null
        every { player.getPlayerSettings().getLocale() } returns Locale.US

        val beforeSettings = PlainTextComponentSerializer.plainText()
            .serialize(service.render(player, MessageKeys.Player.ENTER_WAITING_AREA))
        assertTrue(beforeSettings.contains("认证等待区"), "should fall back to server default locale: $beforeSettings")

        every { player.hasSentPlayerSettings() } returns true
        every { player.getEffectiveLocale() } returns Locale.US
        val afterSettings = PlainTextComponentSerializer.plainText()
            .serialize(service.render(player, MessageKeys.Player.ENTER_WAITING_AREA))
        assertTrue(
            afterSettings.contains("authentication waiting area"),
            "should honour client locale after settings arrive: $afterSettings",
        )
    }

    private fun newService(): MessageService {
        return MessageService(tempDir, ComponentLogger.logger("MessageServiceTest"))
    }
}

