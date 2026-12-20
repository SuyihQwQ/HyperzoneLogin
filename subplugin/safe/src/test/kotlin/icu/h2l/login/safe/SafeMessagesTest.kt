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

package icu.h2l.login.safe

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.tomlj.Toml

class SafeMessagesTest {
    private lateinit var messages: RecordingMessageService

    @BeforeEach
    fun setUp() {
        messages = RecordingMessageService()
        messages.bind()
    }

    @Test
    fun `message helpers render expected keys and placeholders`() {
        SafeMessages.usernamePatternInvalid()
        SafeMessages.ipCooldown(42)
        SafeMessages.globalRateLimited(true)
        SafeMessages.ipRateLimited(null)
        SafeMessages.ipConcurrentLimitReached(3)

        assertEquals(
            listOf(
                "safe.username.pattern-invalid",
                "safe.ip-cooldown",
                "safe.global-rate-limited.strict",
                "safe.ip-rate-limited.normal",
                "safe.ip-concurrent-limit",
            ),
            messages.calls.map { it.key }
        )
        val seconds = messages.calls[1].placeholders.single { it.name == "seconds" }
        assertEquals("42", (seconds as icu.h2l.api.message.HyperZoneMessagePlaceholder.Text).value)
    }

    @Test
    fun `all safe message keys exist in both bundled locales`() {
        val keys = listOf(
            "username.length-invalid", "username.whitespace-invalid", "username.pattern-invalid",
            "entry-rejected", "auth-failure-cooldown", "ip-cooldown",
            "global-rate-limited.normal", "global-rate-limited.strict",
            "ip-rate-limited.cooldown", "ip-rate-limited.normal", "ip-rate-limited.strict",
            "ip-concurrent-limit",
        )
        for (locale in listOf("en_us", "zh_cn")) {
            val stream = requireNotNull(javaClass.getResourceAsStream("/messages/safe/$locale.toml"))
            val root = Toml.parse(stream)
            for (key in keys) {
                val value = root.get(listOf("safe") + key.split("."))
                assertNotNull(value, "$locale.toml 缺少键 safe.$key")
            }
        }
    }
}
