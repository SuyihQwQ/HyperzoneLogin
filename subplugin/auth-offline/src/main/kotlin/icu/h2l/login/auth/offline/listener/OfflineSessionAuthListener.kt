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

package icu.h2l.login.auth.offline.listener

import com.velocitypowered.api.event.Subscribe
import icu.h2l.api.event.auth.LoginHandleRequestEvent
import icu.h2l.api.event.auth.LoginHandleResult
import icu.h2l.api.profile.HyperZoneCredentialFlowProvider
import icu.h2l.login.auth.offline.service.OfflineAuthService
import java.util.concurrent.CompletableFuture

class OfflineSessionAuthListener(
    private val authService: OfflineAuthService
) {

    @Subscribe
    fun onLoginHandleRequest(event: LoginHandleRequestEvent) {
        if (event.proxyPlayer.isOnlineMode) {
            return
        }
        if (event.hyperZonePlayer.hasAttachedUser()) {
            return
        }

        event.claim("auth-offline:auto-session") { context ->
            val hyperPlayer = event.hyperZonePlayer
            val sessionResult = authService.tryAutoLoginPrepare(context.proxyPlayer)
            if (sessionResult != null) {
                sessionResult.message?.let(context.session::sendMessage)
                if (sessionResult.passed) {
                    val credential = sessionResult.credential
                    if (credential == null) {
                        return@claim CompletableFuture.completedFuture(LoginHandleResult.success())
                    }
                    if (hyperPlayer.getSubmittedCredentials().isEmpty()) {
                        return@claim CompletableFuture.completedFuture(
                            LoginHandleResult.success(
                                credential = credential,
                                userUUIDHint = credential.getBoundUserUUID(),
                            )
                        )
                    }
                    // 会话里已有凭证（例如上次 attach 失败残留）时不能再次 submit，改为重试 overVerify。
                    val verified = runCatching {
                        HyperZoneCredentialFlowProvider.get().overVerify(hyperPlayer)
                    }
                    if (verified.isSuccess && hyperPlayer.hasAttachedUser()) {
                        return@claim CompletableFuture.completedFuture(LoginHandleResult.success())
                    }
                    return@claim CompletableFuture.completedFuture(
                        LoginHandleResult.failed("offline session credential could not be attached")
                    )
                }
                return@claim CompletableFuture.completedFuture(
                    LoginHandleResult.failed("offline session rejected")
                )
            }

            val pendingResult = authService.completePendingRegistration(context.proxyPlayer)
            if (pendingResult.handled) {
                pendingResult.message?.let(context.session::sendMessage)
                return@claim CompletableFuture.completedFuture(
                    if (pendingResult.passed) {
                        LoginHandleResult.success()
                    } else {
                        LoginHandleResult.failed("offline pending registration completion failed")
                    }
                )
            }

            CompletableFuture.completedFuture(
                LoginHandleResult.failed("offline session unavailable")
            )
        }
    }
}
