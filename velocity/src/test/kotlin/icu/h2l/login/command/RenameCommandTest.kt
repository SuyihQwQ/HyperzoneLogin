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

package icu.h2l.login.command

import com.velocitypowered.api.event.EventManager
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.command.HyperChatCommandInvocation
import icu.h2l.api.event.auth.LoginRenameEvent
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import icu.h2l.api.profile.HyperZoneCredential
import icu.h2l.api.vServer.HyperZoneVServerAdapter
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.config.CoreConfig
import icu.h2l.login.config.MessagesConfig
import icu.h2l.login.manager.HyperZonePlayerManager
import icu.h2l.login.manager.LoginManager
import icu.h2l.login.message.MessageService
import icu.h2l.login.player.VelocityHyperZonePlayer
import icu.h2l.login.profile.VelocityHyperZoneUserService
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.logger.slf4j.ComponentLogger
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import util.MockStaticUtil

class RenameCommandTest {
    @TempDir
    lateinit var dataDirectory: Path

    private lateinit var main: HyperZoneLoginMain
    private lateinit var eventManager: EventManager
    private lateinit var adapter: HyperZoneVServerAdapter
    private lateinit var loginManager: LoginManager
    private lateinit var userService: VelocityHyperZoneUserService
    private lateinit var player: Player
    private lateinit var hyperPlayer: VelocityHyperZonePlayer
    private lateinit var oldCredential: HyperZoneCredential
    private lateinit var renamedCredential: HyperZoneCredential
    private val command = RenameCommand()

    @BeforeEach
    fun setUp() {
        MockStaticUtil.setCoreConfig(CoreConfig())
        val proxy = mockk<ProxyServer>(relaxed = true)
        eventManager = mockk()
        every { proxy.eventManager } returns eventManager
        every { eventManager.fire(any<Any>()) } answers { CompletableFuture.completedFuture(firstArg()) }

        val logger = ComponentLogger.logger("RenameCommandTest")
        main = HyperZoneLoginMain(proxy, logger, dataDirectory, mockk<HyperZoneApi>(relaxed = true))
        val messageService = MessageService(dataDirectory, logger).also { it.load(MessagesConfig()) }
        main.messageService = messageService
        HyperZoneMessageServiceProvider.bind(messageService)

        loginManager = mockk(relaxed = true)
        main.loginManager = loginManager
        userService = mockk(relaxed = true)
        main.userService = userService
        adapter = mockk(relaxed = true)
        main.activeVServerAdapter = adapter

        player = mockk(relaxed = true)
        hyperPlayer = mockk(relaxed = true)
        oldCredential = mockk(relaxed = true)
        every { hyperPlayer.hasAttachedUser() } returns false
        every { hyperPlayer.registrationName } returns "OldName"
        every { hyperPlayer.logLabel } returns "OldName"
        every { hyperPlayer.getSubmittedCredentials() } returns listOf(oldCredential)
        every { adapter.isPlayerInWaitingArea(player) } returns true

        every { oldCredential.channelId } returns "offline"
        every { oldCredential.getBoundUserUUID() } returns null
        every { oldCredential.getSuggestedGameUuid() } returns null
        every { oldCredential.getRegistrationName() } returns "OldName"

        renamedCredential = mockk(relaxed = true)
        every { renamedCredential.channelId } returns "offline"
        every { renamedCredential.getBoundUserUUID() } returns null
        every { renamedCredential.getRegistrationName() } returns "NewName"
        every { oldCredential.withRegistrationName("NewName") } returns renamedCredential
        every { userService.getCreateBlockedReason(renamedCredential) } returns null

        mockkObject(HyperZonePlayerManager)
        every { HyperZonePlayerManager.getByPlayer(player) } returns hyperPlayer
        every { HyperZonePlayerManager.getByPlayerOrNull(player) } returns hyperPlayer
    }

    @AfterEach
    fun tearDown() {
        unmockkObject(HyperZonePlayerManager)
        MockStaticUtil.clear()
    }

    @Test
    fun `rename only updates session state fires event and retries initiator flow`() {
        command.execute(invocation("NewName"))

        verify(exactly = 1) { hyperPlayer.applyRegistrationName("NewName") }
        verify(exactly = 1) { loginManager.replaceCredential(hyperPlayer, "offline", renamedCredential) }
        verify(exactly = 1) {
            eventManager.fire(match<LoginRenameEvent> { it.newName == "NewName" && it.oldName == "OldName" })
        }
        verify(exactly = 1) { adapter.reJoin(player) }
        // AGENT.MD §3: /rename 不得直接 create/bind/attach。
        verify(exactly = 0) { userService.createUser(any<HyperZoneCredential>()) }
        verify(exactly = 0) { userService.bindSubmittedCredentials(any(), any()) }
        verify(exactly = 0) { loginManager.attachUser(any(), any()) }
    }

    @Test
    fun `rename rejects attached players`() {
        every { hyperPlayer.hasAttachedUser() } returns true

        command.execute(invocation("NewName"))

        verify(exactly = 0) { hyperPlayer.applyRegistrationName(any()) }
        verify(exactly = 0) { eventManager.fire(any<LoginRenameEvent>()) }
        verify(exactly = 0) { adapter.reJoin(player) }
    }

    @Test
    fun `rename rejects players outside the waiting area`() {
        every { adapter.isPlayerInWaitingArea(player) } returns false

        command.execute(invocation("NewName"))

        verify(exactly = 0) { hyperPlayer.applyRegistrationName(any()) }
        verify(exactly = 0) { eventManager.fire(any<LoginRenameEvent>()) }
        verify(exactly = 0) { adapter.reJoin(player) }
    }

    @Test
    fun `rename without pending credentials reports missing credentials instead of context conflict`() {
        every { hyperPlayer.getSubmittedCredentials() } returns emptyList()
        val sent = mutableListOf<Component>()
        every { player.sendMessage(any<Component>()) } answers { sent += firstArg<Component>() }

        command.execute(invocation("NewName"))

        val text = PlainTextComponentSerializer.plainText().serialize(sent.single())
        assertTrue(text.contains("当前没有可修改的待建档信息"), text)
        verify(exactly = 0) { loginManager.replaceCredential(any(), any(), any()) }
        verify(exactly = 0) { adapter.reJoin(player) }
    }

    @Test
    fun `rename rejects channels that do not support registration name change`() {
        every { oldCredential.withRegistrationName("NewName") } throws
            UnsupportedOperationException("rename not supported")

        command.execute(invocation("NewName"))

        verify(exactly = 0) { hyperPlayer.applyRegistrationName(any()) }
        verify(exactly = 0) { loginManager.replaceCredential(any(), any(), any()) }
        verify(exactly = 0) { eventManager.fire(any<LoginRenameEvent>()) }
        verify(exactly = 0) { adapter.reJoin(player) }
    }

    @Test
    fun `rename rejects blocked names without touching session state`() {
        every { userService.getCreateBlockedReason(renamedCredential) } returns "name taken"

        command.execute(invocation("NewName"))

        verify(exactly = 0) { hyperPlayer.applyRegistrationName(any()) }
        verify(exactly = 0) { loginManager.replaceCredential(any(), any(), any()) }
        verify(exactly = 0) { eventManager.fire(any<LoginRenameEvent>()) }
        verify(exactly = 0) { adapter.reJoin(player) }
    }

    @Test
    fun `rename rolls back session state when event dispatch fails`() {
        every { eventManager.fire(any<Any>()) } answers {
            if (firstArg<Any>() is LoginRenameEvent) {
                CompletableFuture.failedFuture(IllegalStateException("event failed"))
            } else {
                CompletableFuture.completedFuture(firstArg<Any>())
            }
        }

        command.execute(invocation("NewName"))

        verify(exactly = 1) { hyperPlayer.applyRegistrationName("NewName") }
        verify(exactly = 1) { hyperPlayer.clearRegistrationName() }
        verify(exactly = 1) { loginManager.replaceCredential(hyperPlayer, "offline", oldCredential) }
        verify(exactly = 0) { adapter.reJoin(player) }
    }

    private fun invocation(name: String): HyperChatCommandInvocation {
        val invocation = mockk<HyperChatCommandInvocation>()
        every { invocation.source() } returns player
        every { invocation.arguments() } returns arrayOf(name)
        every { invocation.alias() } returns "rename"
        return invocation
    }
}
