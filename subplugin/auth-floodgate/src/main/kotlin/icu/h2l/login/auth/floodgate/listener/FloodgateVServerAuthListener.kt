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

package icu.h2l.login.auth.floodgate.listener

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import icu.h2l.api.event.auth.LoginHandleRequestEvent
import icu.h2l.api.event.auth.LoginHandleResult
import icu.h2l.login.auth.floodgate.config.FloodgateDebug
import icu.h2l.api.player.getChannel
import icu.h2l.login.auth.floodgate.FloodgateMessages
import icu.h2l.login.auth.floodgate.service.FloodgateAuthService
import io.netty.channel.Channel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

class FloodgateVServerAuthListener(
    private val authService: FloodgateAuthService
) {
    /**
     * 已完成过一次登录派发的 channel。
     *
     * 阻塞认证回落到等待区后的自动重派发不再重复执行 Floodgate 完成流程，
     * 避免重复提示；`/rename`、`/hzl re` 的显式重派发仍会重新执行。
     */
    private val attemptedChannels = ConcurrentHashMap.newKeySet<Channel>()

    @Subscribe(priority = Short.MAX_VALUE)
    fun onLoginHandleRequest(event: LoginHandleRequestEvent) {
        event.claim("auth-floodgate:primary") { context ->
            val channel = context.proxyPlayer.getChannel()
            if (context.metadata["mode"] != "backend" &&
                context.metadata["source"] == "onAuthServerJoined" &&
                channel in attemptedChannels
            ) {
                FloodgateDebug.log {
                    "onLoginHandleRequest skip redundant waiting-area dispatch channel=$channel player=${context.session.originalName()}"
                }
                return@claim CompletableFuture.completedFuture(
                    LoginHandleResult.failed("floodgate auth already attempted for this session")
                )
            }
            attemptedChannels.add(channel)
            FloodgateDebug.log {
                "onLoginHandleRequest before complete channel=${context.proxyPlayer.getChannel()} player=${context.session.originalName()} attachedUser=${context.session.hasAttachedUser()}"
            }
            val result = authService.complete(
                channel = context.proxyPlayer.getChannel(),
                player = context.proxyPlayer,
                playerName = context.session.originalName()
            )
            FloodgateDebug.log {
                "onLoginHandleRequest after complete channel=${context.proxyPlayer.getChannel()} player=${context.session.originalName()} handled=${result.handled} passed=${result.passed} disconnectOnFailure=${result.disconnectOnFailure} attachedUser=${context.session.hasAttachedUser()}"
            }
            if (!result.handled) {
                return@claim CompletableFuture.completedFuture(
                    LoginHandleResult.failed("not a floodgate player")
                )
            }
            if (!result.passed) {
                if (result.disconnectOnFailure) {
                    context.proxyPlayer.disconnect(result.userMessage ?: FloodgateMessages.genericDisconnect(context.proxyPlayer))
                } else {
                    result.userMessage?.let(context.session::sendMessage)
                }
                return@claim CompletableFuture.completedFuture(
                    LoginHandleResult.failed("floodgate authentication rejected")
                )
            }
            CompletableFuture.completedFuture(
                LoginHandleResult.success(
                    credential = result.credential,
                    userUUIDHint = result.userUUIDHint,
                )
            )
        }
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        val channel = event.player.getChannel()
        attemptedChannels.remove(channel)
        authService.clear(channel)
    }
}
