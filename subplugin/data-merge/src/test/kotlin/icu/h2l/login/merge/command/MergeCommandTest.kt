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

package icu.h2l.login.merge.command

import com.velocitypowered.api.command.CommandSource
import icu.h2l.login.merge.RecordingMessageService
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor

class MergeCommandTest {
    private lateinit var messages: RecordingMessageService
    private lateinit var sender: CommandSource

    @BeforeEach
    fun setUp() {
        messages = RecordingMessageService()
        messages.bind()
        sender = mockk(relaxed = true)
    }

    @Test
    fun `executeMigration returns immediately and completes on executor`() {
        val queued = ArrayDeque<Runnable>()
        val executor = Executor { queued.addLast(it) }
        val command = MergeCommand(
            runMlMigration = { "profiles(created=1)" },
            runAmMigration = { "offlineAuth(created=2)" },
            executor = executor,
        )

        val result = command.executeMigration(sender, "ml") { "profiles(created=1)" }

        assertEquals(1, result)
        assertEquals(listOf("data-merge.start.ml"), messages.calls.map { it.key })
        assertEquals(1, queued.size)

        queued.removeFirst().run()

        assertEquals(
            listOf("data-merge.start.ml", "data-merge.completed", "data-merge.detail-log"),
            messages.calls.map { it.key }
        )
        assertEquals("profiles(created=1)", messages.calls[1].placeholders["summary"])
        assertEquals("merge-ml.log", messages.calls[2].placeholders["file_name"])
    }

    @Test
    fun `executeMigration rejects concurrent runs until previous task finishes`() {
        val queued = ArrayDeque<Runnable>()
        val executor = Executor { queued.addLast(it) }
        val command = MergeCommand({ "ml" }, { "am" }, executor)

        command.executeMigration(sender, "ml") { "ml" }
        command.executeMigration(sender, "am") { "am" }

        assertEquals(
            listOf("data-merge.start.ml", "data-merge.already-running"),
            messages.calls.map { it.key }
        )
        assertEquals(1, queued.size)

        queued.removeFirst().run()
        assertEquals(0, queued.size)

        command.executeMigration(sender, "am") { "am" }
        assertEquals(1, queued.size)
        queued.removeFirst().run()

        assertEquals(
            listOf(
                "data-merge.start.ml",
                "data-merge.already-running",
                "data-merge.completed",
                "data-merge.detail-log",
                "data-merge.start.am",
                "data-merge.completed",
                "data-merge.detail-log",
            ),
            messages.calls.map { it.key }
        )
    }

    @Test
    fun `executeMigration reports exception message and falls back to class name`() {
        val command = MergeCommand({ "ml" }, { "am" }, Executor { it.run() })

        command.executeMigration(sender, "ml") { throw IllegalStateException("database locked") }
        command.executeMigration(sender, "am") { throw NullPointerException() }

        assertEquals(
            listOf(
                "data-merge.start.ml",
                "data-merge.failed",
                "data-merge.start.am",
                "data-merge.failed",
            ),
            messages.calls.map { it.key }
        )
        assertEquals("database locked", messages.calls[1].placeholders["reason"])
        assertEquals("NullPointerException", messages.calls[3].placeholders["reason"])
        verify(exactly = 4) { sender.sendMessage(any()) }
    }
}
