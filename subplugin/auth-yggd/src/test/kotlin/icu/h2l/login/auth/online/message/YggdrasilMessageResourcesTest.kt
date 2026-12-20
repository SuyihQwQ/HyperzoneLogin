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

package icu.h2l.login.auth.online.message

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.tomlj.Toml

class YggdrasilMessageResourcesTest {
    private fun load(locale: String) =
        requireNotNull(javaClass.classLoader.getResourceAsStream("messages/auth-yggd/$locale.toml")) {
            "missing auth-yggd/$locale.toml"
        }.use { Toml.parse(it) }

    @Test
    fun `first batch failure prompts are no longer sent to players`() {
        for (locale in listOf("zh_cn", "en_us")) {
            val toml = load(locale)
            assertNull(toml.get("auth-yggd.first-batch-failed"), locale)
            assertNull(toml.get("auth-yggd.first-batch-failed-with-status"), locale)
            assertNull(toml.get("auth-yggd.first-batch-timeout"), locale)
        }
    }

    @Test
    fun `player-facing failure reasons do not expose technical details`() {
        for (locale in listOf("zh_cn", "en_us")) {
            val toml = load(locale)
            for (key in listOf(
                "request-failed",
                "response-parse-failed",
                "unexpected-status",
                "entry-exception",
                "all-entries-failed",
                "user-create-failed",
                "entry-bind-failed",
                "entry-bind-conflict",
                "auth-task-failed",
            )) {
                val value = toml.getString("auth-yggd.reason.$key")
                assertTrue(value != null, "$locale: auth-yggd.reason.$key missing")
                for (placeholder in listOf("<detail>", "<details>", "<entry>", "<status>", "<count>")) {
                    assertFalse(
                        value!!.contains(placeholder),
                        "$locale: auth-yggd.reason.$key should not expose $placeholder: $value"
                    )
                }
            }
        }
    }

    @Test
    fun `zh_cn failure reasons contain no english technical text`() {
        val toml = load("zh_cn")
        toml.dottedKeySet()
            .filter { it.startsWith("auth-yggd.reason.") }
            .forEach { key ->
                val value = toml.getString(key) ?: return@forEach
                val plain = value.replace(Regex("<[^>]+>"), "")
                assertFalse(
                    plain.any { it in 'A'..'Z' || it in 'a'..'z' },
                    "$key should be plain Chinese without English details: $plain"
                )
            }
    }
}
