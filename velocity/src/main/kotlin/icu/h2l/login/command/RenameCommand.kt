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

import com.mojang.brigadier.arguments.StringArgumentType
import com.velocitypowered.api.command.BrigadierCommand
import com.velocitypowered.api.proxy.Player
import icu.h2l.api.command.HyperChatBrigadierRegistration
import icu.h2l.api.command.HyperChatCommandExecutor
import icu.h2l.api.command.HyperChatCommandInvocation
import icu.h2l.api.event.auth.LoginRenameEvent
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.manager.HyperZonePlayerManager
import icu.h2l.login.message.MessageKeys
import icu.h2l.login.profile.resolvePendingUserCreateContext

/**
 * 等待区 `/rename`：只修改当前等待区会话的临时待建档注册名。
 *
 * 职责边界（见 AGENT.MD §3/§4）：
 * - 仅允许仍在等待区、尚未 attach、存在待建档上下文且新名称通过建档校验的玩家使用；
 * - 只更新本次会话的 `registrationName` 与待建档凭证，触发 `LoginRenameEvent`；
 * - 仅重试事件发起者本人的等待区认证流程，不直接创建 User、不写绑定、不 attach；
 * - 不得作为 attach 之后的游戏区改名入口，也不得影响其他等待区玩家。
 */
class RenameCommand : HyperChatCommandExecutor {
    override fun execute(invocation: HyperChatCommandInvocation) {
        val source = invocation.source()
        val main = HyperZoneLoginMain.getInstance()
        val messages = main.messageService
        if (source !is Player) {
            messages.send(source, MessageKeys.Common.ONLY_PLAYER)
            return
        }

        val args = invocation.arguments()
        if (args.size != 1 || args[0].isBlank()) {
            messages.send(source, MessageKeys.Rename.USAGE)
            return
        }

        val hyperZonePlayer = runCatching {
            HyperZonePlayerManager.getByPlayer(source)
        }.getOrElse {
            messages.send(source, MessageKeys.Common.PLAYER_STATE_UNAVAILABLE)
            return
        }

        if (hyperZonePlayer.hasAttachedUser()) {
            messages.send(source, MessageKeys.Rename.NOT_IN_WAITING_AREA)
            return
        }

        val adapter = main.serverAdapter
        if (adapter == null || !adapter.isPlayerInWaitingArea(source)) {
            messages.send(source, MessageKeys.Rename.NOT_IN_WAITING_AREA)
            return
        }

        val newRegistrationName = args[0].trim()
        val currentRegistrationName = hyperZonePlayer.registrationName ?: hyperZonePlayer.logLabel
        if (newRegistrationName.equals(currentRegistrationName, ignoreCase = true)) {
            messages.send(source, MessageKeys.Rename.SAME_AS_CURRENT)
            return
        }

        val submittedCredentials = hyperZonePlayer.getSubmittedCredentials()
        if (submittedCredentials.isEmpty()) {
            messages.send(source, MessageKeys.Rename.NO_CREDENTIALS)
            return
        }
        val pendingContext = resolvePendingUserCreateContext(submittedCredentials) ?: run {
            messages.send(source, MessageKeys.Rename.CONTEXT_CONFLICT)
            return
        }
        if (!pendingContext.hasUnboundCredentials) {
            messages.send(source, MessageKeys.Rename.CONTEXT_CONFLICT)
            return
        }

        val pendingCredential = submittedCredentials
            .singleOrNull { it.getBoundUserUUID() == null } ?: run {
            messages.send(source, MessageKeys.Rename.CONTEXT_CONFLICT)
            return
        }

        val renamedCredential = try {
            pendingCredential.withRegistrationName(newRegistrationName)
        } catch (_: UnsupportedOperationException) {
            null
        } ?: run {
            messages.send(source, MessageKeys.Rename.UNSUPPORTED)
            return
        }

        // 按与 createUser 相同的候选推导规则做建档预检，避免 useHzlUuidAsDefaultIdentity=false 时预检与实际不一致。
        val createBlockedReason = main.userService.getCreateBlockedReason(renamedCredential)
        if (createBlockedReason != null) {
            messages.send(
                source,
                MessageKeys.Rename.CREATE_BLOCKED,
                HyperZoneMessagePlaceholder.text("reason", createBlockedReason)
            )
            return
        }

        val oldRegistrationName = hyperZonePlayer.registrationName
        val renameApplied = runCatching {
            hyperZonePlayer.applyRegistrationName(newRegistrationName)
            main.loginManager.replaceCredential(hyperZonePlayer, pendingCredential.channelId, renamedCredential)
            main.proxy.eventManager.fire(
                LoginRenameEvent(
                    proxyPlayer = source,
                    hyperZonePlayer = hyperZonePlayer,
                    oldName = oldRegistrationName,
                    newName = newRegistrationName,
                )
            ).join()
        }

        renameApplied.onFailure { throwable ->
            // 回滚会话内已应用的临时状态，避免留下半改状态；
            // 清空显式 override 后 registrationName 会回退到回滚后的待建档凭证名（即原临时名）。
            runCatching { hyperZonePlayer.clearRegistrationName() }
            runCatching {
                main.loginManager.replaceCredential(hyperZonePlayer, renamedCredential.channelId, pendingCredential)
            }
            messages.send(
                source,
                MessageKeys.Rename.EVENT_FAILED,
                HyperZoneMessagePlaceholder.text(
                    "reason",
                    throwable.message?.takeUnless { it.isBlank() } ?: throwable.javaClass.simpleName
                )
            )
            return
        }

        messages.send(
            source,
            MessageKeys.Rename.REMEMBER_NAME,
            HyperZoneMessagePlaceholder.text("name", newRegistrationName)
        )

        // 仅重试事件发起者本人的等待区流程。
        main.triggerVServerReJoinForPlayer(source)

        val remainingBlockedReason = main.userService.getCreateBlockedReason(renamedCredential)
        if (remainingBlockedReason != null) {
            messages.send(
                source,
                MessageKeys.Rename.LINK_REQUIRED,
                HyperZoneMessagePlaceholder.text("reason", remainingBlockedReason)
            )
        } else {
            messages.send(
                source,
                MessageKeys.Rename.SUCCESS,
                HyperZoneMessagePlaceholder.text("name", newRegistrationName)
            )
        }
    }

    companion object {
        fun brigadier(): HyperChatBrigadierRegistration {
            return HyperChatBrigadierRegistration { context ->
                context.literal()
                    .then(
                        BrigadierCommand.requiredArgumentBuilder("name", StringArgumentType.word())
                            .executes { commandContext ->
                                context.execute(
                                    commandContext.source,
                                    args = arrayOf(StringArgumentType.getString(commandContext, "name"))
                                )
                            }
                    )
            }
        }
    }
}
