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

package icu.h2l.login.util

import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.listener.PlayerAreaLifecycleListener
import icu.h2l.login.manager.HyperZonePlayerManager
import icu.h2l.login.message.MessageKeys

internal data class ConnectMessageKeys(
    val noTarget: String,
    val serverMissing: String,
    val failureException: String,
    val failureReason: String,
    val unknownReason: String,
) {
    companion object {
        val EXIT = ConnectMessageKeys(
            noTarget = MessageKeys.BackendAuth.EXIT_NO_TARGET,
            serverMissing = MessageKeys.BackendAuth.EXIT_SERVER_MISSING,
            failureException = MessageKeys.BackendAuth.EXIT_FAILURE_EXCEPTION,
            failureReason = MessageKeys.BackendAuth.EXIT_FAILURE_REASON,
            unknownReason = MessageKeys.BackendAuth.UNKNOWN_REASON,
        )
        val VERIFIED = ConnectMessageKeys(
            noTarget = MessageKeys.BackendAuth.VERIFIED_NO_TARGET,
            serverMissing = MessageKeys.BackendAuth.VERIFIED_SERVER_MISSING,
            failureException = MessageKeys.BackendAuth.VERIFIED_FAILURE_EXCEPTION,
            failureReason = MessageKeys.BackendAuth.VERIFIED_FAILURE_REASON,
            unknownReason = MessageKeys.BackendAuth.UNKNOWN_REASON,
        )
    }
}

/**
 * 将玩家连接到指定服务器，处理"无目标"、"服务器不存在"、"连接失败"等各种异常情况并发送相应消息。
 *
 * @param resolvedServerName 已经解析好的目标服务器名称，null 表示没有可用目标。
 */
internal fun connectPlayerToServer(
    player: Player,
    proxyServer: ProxyServer,
    resolvedServerName: String?,
    keys: ConnectMessageKeys,
): Boolean {
    val messages = HyperZoneLoginMain.getInstance().messageService
    val hyperPlayer = HyperZonePlayerManager.getByPlayerOrNull(player)

    if (resolvedServerName == null) {
        PlayerAreaLifecycleListener.clearPendingWaitingAreaLeave(player)
        hyperPlayer?.resumeMessageDelivery()
        player.sendMessage(messages.render(player, keys.noTarget))
        return false
    }

    val target = proxyServer.getServer(resolvedServerName).orElse(null)
    if (target == null) {
        PlayerAreaLifecycleListener.clearPendingWaitingAreaLeave(player)
        hyperPlayer?.resumeMessageDelivery()
        player.sendMessage(
            messages.render(
                player,
                keys.serverMissing,
                HyperZoneMessagePlaceholder.text("server", resolvedServerName),
            )
        )
        return false
    }

    hyperPlayer?.suspendMessageDelivery()
    player.createConnectionRequest(target).connect().whenComplete { result, throwable ->
        if (throwable != null) {
            PlayerAreaLifecycleListener.clearPendingWaitingAreaLeave(player)
            hyperPlayer?.resumeMessageDelivery()
            player.sendMessage(
                messages.render(
                    player,
                    keys.failureException,
                    HyperZoneMessagePlaceholder.text(
                        "reason",
                        throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName,
                    ),
                )
            )
            return@whenComplete
        }

        if (result == null || !result.isSuccessful) {
            PlayerAreaLifecycleListener.clearPendingWaitingAreaLeave(player)
            hyperPlayer?.resumeMessageDelivery()
            val reason = result?.reasonComponent?.orElse(null)
            val reasonPlaceholder = if (reason != null) {
                HyperZoneMessagePlaceholder.component("reason", reason)
            } else {
                HyperZoneMessagePlaceholder.component("reason", messages.render(player, keys.unknownReason))
            }
            player.sendMessage(messages.render(player, keys.failureReason, reasonPlaceholder))
        }
    }
    return true
}
