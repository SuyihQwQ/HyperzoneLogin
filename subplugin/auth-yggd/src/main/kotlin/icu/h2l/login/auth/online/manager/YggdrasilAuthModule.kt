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

import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.api.event.auth.AuthenticationFailureEvent
import icu.h2l.api.event.auth.LoginHandleResult
import icu.h2l.api.event.auth.LoginHandleSession
import icu.h2l.api.log.info
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.player.getChannel
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.online.config.YggdrasilDebug
import icu.h2l.login.auth.online.db.EntryDatabaseHelper
import icu.h2l.login.auth.online.db.EntryTableManager
import icu.h2l.login.auth.online.iface.YggdrasilAuthFlow
import icu.h2l.login.auth.online.message.YggdrasilMessages
import icu.h2l.login.auth.online.record.PreparedYggdrasilAuth
import icu.h2l.login.auth.online.record.WaitingAreaContext
import icu.h2l.login.auth.online.record.YggdrasilAuthRequestContext
import icu.h2l.login.auth.online.record.YggdrasilAuthResult
import icu.h2l.login.auth.online.record.YggdrasilFailureReason
import icu.h2l.login.auth.online.service.YggdrasilCredentialService
import icu.h2l.login.auth.online.service.YggdrasilProfileAuthenticatedDispatcher
import icu.h2l.login.auth.online.service.YggdrasilRemoteAuthService
import io.netty.channel.Channel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.kyori.adventure.text.Component
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * 验证管理器
 * 负责管理玩家的一层登入状态和 Yggdrasil 验证总流程。
 */
class YggdrasilAuthModule(
    private val proxy: ProxyServer,
    entryConfigManager: EntryConfigManager,
    private val databaseManager: HyperZoneDatabaseManager,
    entryTableManager: EntryTableManager,
    entryDatabaseHelper: EntryDatabaseHelper,
    userService: HyperZoneUserService,
    private val playerAccessor: HyperZonePlayerAccessor
) : YggdrasilAuthFlow {
    private val credentialService = YggdrasilCredentialService(
        entryConfigManager = entryConfigManager,
        userService = userService,
        entryDatabaseHelper = entryDatabaseHelper
    )
    private val remoteAuthService = YggdrasilRemoteAuthService(
        proxy = proxy,
        entryConfigManager = entryConfigManager,
        databaseManager = databaseManager,
        entryTableManager = entryTableManager,
        userService = userService,
        credentialService = credentialService
    )
    private val profileAuthenticatedDispatcher = YggdrasilProfileAuthenticatedDispatcher(proxy)

    private val preparedAuthResults = ConcurrentHashMap<Channel, PreparedYggdrasilAuth>()
    private val waitingAreaPlayers = ConcurrentHashMap<Channel, WaitingAreaContext>()
    private val inFlightAuthJobs = ConcurrentHashMap<Channel, Job>()
    private val waitingAreaClaimFutures = ConcurrentHashMap<Channel, MutableList<CompletableFuture<LoginHandleResult>>>()

    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun startYggdrasilAuth(
        channel: Channel,
        username: String,
        uuid: java.util.UUID,
        serverId: String,
        playerIp: String?
    ) {
        YggdrasilDebug.log { "[YggdrasilFlow] 请求启动验证: user=$username" }
        if (preparedAuthResults.containsKey(channel)) {
            YggdrasilDebug.log { "玩家 $username 已有验证结果，跳过重复验证请求" }
            return
        }

        val hyperZonePlayer = playerAccessor.getByChannelOrNull(channel)
        if (hyperZonePlayer == null) {
            YggdrasilDebug.log {
                "[YggdrasilFlow] 玩家已离线，跳过启动验证: user=$username channel=${channel.id().asShortText()}"
            }
            return
        }
        hyperZonePlayer.sendMessage(YggdrasilMessages.authInProgress(hyperZonePlayer))

        val authContext = YggdrasilAuthRequestContext(
            channel = channel,
            username = username,
            uuid = uuid,
            serverId = serverId,
            playerIp = playerIp
        )

        var jobToStart: Job? = null
        var skipReason: String? = null
        inFlightAuthJobs.compute(channel) { _, existingJob ->
            if (preparedAuthResults.containsKey(channel)) {
                skipReason = "玩家 $username 已有验证结果，跳过重复验证请求"
                return@compute existingJob
            }

            if (existingJob?.isActive == true) {
                skipReason = "玩家 $username 验证任务进行中，跳过重复验证请求"
                return@compute existingJob
            }

            coroutineScope.launch(start = CoroutineStart.LAZY) {
                try {
                    YggdrasilDebug.log { "[YggdrasilFlow] 验证任务开始执行: user=$username" }
                    val result = try {
                        remoteAuthService.authenticate(authContext)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (throwable: Throwable) {
                        YggdrasilDebug.log {
                            "[YggdrasilFlow] 验证任务异常: user=$username, reason=${throwable.message}"
                        }
                        YggdrasilAuthResult.Failed(
                            YggdrasilFailureReason.AuthTaskFailed(throwable.message)
                        )
                    }
                    val preparedAuth = prepareAuthResult(channel, username, result)
                    if (preparedAuth == null) {
                        YggdrasilDebug.log {
                            "[YggdrasilFlow] 玩家已离线，丢弃验证结果: user=$username channel=${channel.id().asShortText()}"
                        }
                        preparedAuthResults.remove(channel)
                        return@launch
                    }
                    preparedAuthResults[channel] = preparedAuth
                    YggdrasilDebug.log {
                        "[YggdrasilFlow] 验证任务完成并缓存结果: user=$username, result=${preparedAuth.result.javaClass.simpleName}"
                    }
                    waitingAreaPlayers[channel]?.let { waitingAreaContext ->
                        runCatching {
                            finalizePreparedAuth(
                                player = waitingAreaContext.player,
                                session = waitingAreaContext.session,
                                preparedAuth = preparedAuth
                            )
                        }.onFailure { throwable ->
                            YggdrasilDebug.log {
                                "[YggdrasilFlow] 派发验证结果失败（玩家可能已离线）: user=$username, reason=${throwable.message}"
                            }
                            if (playerAccessor.getByChannelOrNull(channel) == null) {
                                preparedAuthResults.remove(channel)
                            }
                        }
                    } ?: run {
                        YggdrasilDebug.log {
                            "[YggdrasilFlow] 尚未注册等待区玩家上下文，等待后续 WaitingAreaJoin: user=$username"
                        }
                    }
                } catch (cancelled: CancellationException) {
                    // 断线清理会取消进行中的任务；取消不是认证失败，不能缓存失败结果或继续派发。
                    YggdrasilDebug.log { "[YggdrasilFlow] 验证任务已取消: user=$username" }
                    throw cancelled
                } catch (throwable: Throwable) {
                    // 兜底：任何未预期异常都必须把失败结果交给等待中的 claim，避免玩家一直卡在等待区直到 dispatch 超时。
                    YggdrasilDebug.log {
                        "[YggdrasilFlow] 验证任务未预期异常: user=$username, reason=${throwable.message}"
                    }
                    if (playerAccessor.getByChannelOrNull(channel) == null) {
                        preparedAuthResults.remove(channel)
                        return@launch
                    }
                    val failedResult = YggdrasilAuthResult.Failed(
                        YggdrasilFailureReason.AuthTaskFailed(throwable.message)
                    )
                    preparedAuthResults[channel] = PreparedYggdrasilAuth(result = failedResult)
                    waitingAreaPlayers[channel]?.let { waitingAreaContext ->
                        runCatching {
                            finalizePreparedAuth(
                                player = waitingAreaContext.player,
                                session = waitingAreaContext.session,
                                preparedAuth = preparedAuthResults[channel]!!
                            )
                        }.onFailure { finalizeThrowable ->
                            YggdrasilDebug.log {
                                "[YggdrasilFlow] 派发失败结果异常: user=$username, reason=${finalizeThrowable.message}"
                            }
                        }
                    }
                } finally {
                    inFlightAuthJobs.remove(channel)
                }
            }.also { jobToStart = it }
        }

        skipReason?.let {
            YggdrasilDebug.log { it }
            return
        }

        jobToStart?.start()
    }

    fun getAuthResult(channel: Channel): YggdrasilAuthResult? = preparedAuthResults[channel]?.result

    override fun hasPreparedAuthResult(channel: Channel): Boolean = preparedAuthResults.containsKey(channel)

    override fun isAuthInFlight(channel: Channel): Boolean = inFlightAuthJobs[channel]?.isActive == true

    override fun registerWaitingAreaPlayer(player: Player, waitingAreaPlayer: HyperZonePlayer) {
        val channel = player.getChannel()
        val session = DirectHyperPlayerSession(waitingAreaPlayer)
        waitingAreaPlayers[channel] = WaitingAreaContext(player, session)
        YggdrasilDebug.log { "为玩家 ${player.username} 注册等待区玩家上下文" }

        preparedAuthResults[channel]?.let { preparedAuth ->
            YggdrasilDebug.log {
                "[YggdrasilFlow] 命中已完成结果，等待当前等待区启动事件结束后回调: user=${player.username}"
            }
            dispatchCachedAuthResultLater(channel, player, session, preparedAuth)
        } ?: run {
            YggdrasilDebug.log { "[YggdrasilFlow] 验证结果尚未完成，等待异步回调: user=${player.username}" }
        }
    }

    override fun requestWaitingAreaAuth(
        player: Player,
        session: LoginHandleSession
    ): CompletableFuture<LoginHandleResult> {
        val channel = player.getChannel()
        val future = CompletableFuture<LoginHandleResult>()
        waitingAreaClaimFutures.compute(channel) { _, existing ->
            val list = existing ?: mutableListOf()
            list += future
            list
        }
        waitingAreaPlayers[channel] = WaitingAreaContext(player, session)
        YggdrasilDebug.log { "为玩家 ${player.username} 注册 claim 会话上下文" }
        preparedAuthResults[channel]?.let { preparedAuth ->
            dispatchCachedAuthResultLater(channel, player, session, preparedAuth)
        }
        future.whenComplete { _, _ ->
            waitingAreaClaimFutures.computeIfPresent(channel) { _, existing ->
                existing.remove(future)
                if (existing.isEmpty()) null else existing
            }
        }
        return future
    }

    fun getWaitingAreaPlayer(player: Player): HyperZonePlayer? {
        return (waitingAreaPlayers[player.getChannel()]?.session as? DirectHyperPlayerSession)?.player
    }

    override fun clearPlayerCacheOnDisconnect(player: Player) {
        clearTransientState(player.getChannel())
        YggdrasilDebug.log { "[YggdrasilFlow] 玩家断连，已清理缓存状态: user=${player.username}" }
    }

    private fun prepareAuthResult(
        channel: Channel,
        username: String,
        result: YggdrasilAuthResult
    ): PreparedYggdrasilAuth? {
        val hyperZonePlayer = playerAccessor.getByChannelOrNull(channel)
        if (hyperZonePlayer == null) {
            YggdrasilDebug.log {
                "[YggdrasilFlow] prepareAuthResult 时玩家已离线，跳过结果处理: user=$username channel=${channel.id().asShortText()}"
            }
            return null
        }
        if (result is YggdrasilAuthResult.Success) {
            val registrationNameOverride = hyperZonePlayer.registrationName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val preparation = credentialService.prepareCredentialForSuccessfulAuth(
                handler = hyperZonePlayer,
                result = result,
                registrationNameOverride = registrationNameOverride,
            )
            val preparationFailure = preparation.failureReason
            if (preparationFailure != null) {
                val failedResult = YggdrasilAuthResult.Failed(preparationFailure)
                publishAuthFailure(channel, username, preparationFailure)
                hyperZonePlayer.sendMessage(YggdrasilMessages.profileResolveFailed(hyperZonePlayer, preparationFailure))
                info { "玩家 $username Yggdrasil 验证成功，但 User 解析失败：${preparationFailure.debugSummary()}" }
                return PreparedYggdrasilAuth(
                    result = failedResult,
                    credentialToSubmit = preparation.credentialToSubmit,
                    shouldOverVerify = false,
                    preparation = preparation,
                )
            }

            info { "玩家 $username 通过 Yggdrasil 验证，Entry: ${result.entryId}" }
            hyperZonePlayer.sendMessage(YggdrasilMessages.authSucceeded(hyperZonePlayer))
            profileAuthenticatedDispatcher.fireProfileAuthenticatedEvent(hyperZonePlayer, result)
            return PreparedYggdrasilAuth(
                result = result,
                credentialToSubmit = preparation.credentialToSubmit,
                shouldOverVerify = true,
                preparation = preparation,
            )
        }

        val failureReason: YggdrasilFailureReason = when (result) {
            is YggdrasilAuthResult.Failed -> result.reason
            is YggdrasilAuthResult.Timeout -> YggdrasilFailureReason.Timeout
            is YggdrasilAuthResult.NoEntriesConfigured -> YggdrasilFailureReason.NoEntries
            is YggdrasilAuthResult.Success -> return PreparedYggdrasilAuth(result)
        }
        publishAuthFailure(channel, username, failureReason)
        hyperZonePlayer.sendMessage(YggdrasilMessages.authFailed(hyperZonePlayer, failureReason))
        info { "玩家 $username Yggdrasil 验证失败" }
        YggdrasilDebug.log { "玩家 $username Yggdrasil 验证失败原因: ${failureReason.debugSummary()}" }
        return PreparedYggdrasilAuth(result = result)
    }

    private fun clearTransientStateAfterDispatch(player: Player) {
        clearTransientState(player.getChannel())
        YggdrasilDebug.log { "[YggdrasilFlow] 回调完成后已清理临时状态: user=${player.username}" }
    }

    private fun clearTransientState(channel: Channel) {
        preparedAuthResults.remove(channel)
        waitingAreaPlayers.remove(channel)
        waitingAreaClaimFutures.remove(channel)?.forEach { future ->
            if (!future.isDone && !future.isCancelled) {
                future.complete(LoginHandleResult.failed("yggdrasil flow cleared"))
            }
        }
        inFlightAuthJobs.remove(channel)?.cancel()
    }

    private fun dispatchCachedAuthResultLater(
        channel: Channel,
        player: Player,
        session: LoginHandleSession,
        preparedAuth: PreparedYggdrasilAuth
    ) {
        channel.eventLoop().execute {
            val currentContext = waitingAreaPlayers[channel]
            if (currentContext?.player !== player || currentContext.session !== session) {
                YggdrasilDebug.log {
                    "[YggdrasilFlow] 等待区上下文已变更，跳过延后回调: user=${player.username}"
                }
                return@execute
            }

            finalizePreparedAuth(player, session, preparedAuthResults[channel] ?: preparedAuth)
        }
    }

    private fun finalizePreparedAuth(
        player: Player,
        session: LoginHandleSession,
        preparedAuth: PreparedYggdrasilAuth
    ) {
        val channel = player.getChannel()
        // 认证结果可能早于等待区 claim 注册完成；此时保留缓存结果，等 claim 到来时再派发，
        // 避免提前清理状态导致 claim 永远等不到结果。
        if (!session.hasAttachedUser() && waitingAreaClaimFutures[channel].isNullOrEmpty()) {
            YggdrasilDebug.log {
                "[YggdrasilFlow] 尚无等待中的 claim，保留验证结果等待后续派发: user=${player.username}"
            }
            return
        }
        try {
            if (session.hasAttachedUser()) {
                completeWaitingAreaClaims(channel, LoginHandleResult.success())
                return
            }

            if (!preparedAuth.shouldOverVerify) {
                val failureReason = when (val result = preparedAuth.result) {
                    is YggdrasilAuthResult.Failed -> result.reason
                    is YggdrasilAuthResult.Timeout -> YggdrasilFailureReason.Timeout
                    is YggdrasilAuthResult.NoEntriesConfigured -> YggdrasilFailureReason.NoEntries
                    is YggdrasilAuthResult.Success -> YggdrasilFailureReason.VerificationNotReady
                }
                completeWaitingAreaClaims(
                    channel,
                    LoginHandleResult.failed(failureReason.debugSummary())
                )
                return
            }

            val hyperPlayer = playerAccessor.getByChannelOrNull(channel)
            if (hyperPlayer == null) {
                YggdrasilDebug.log {
                    "[YggdrasilFlow] 派发验证结果时玩家已离线，终止等待区 claim: user=${player.username}"
                }
                completeWaitingAreaClaims(channel, LoginHandleResult.failed("player disconnected"))
                return
            }
            val success = preparedAuth.result as? YggdrasilAuthResult.Success
            val preparation = preparedAuth.preparation
            val credential = if (success != null && preparation != null) {
                // 提交点显式写库：只有真正要把凭证交给核心时才创建 User / 写入 Entry 绑定。
                val commit = credentialService.commitPreparedAuth(hyperPlayer, success, preparation)
                val commitFailure = commit.failureReason
                if (commitFailure != null) {
                    hyperPlayer.sendMessage(YggdrasilMessages.verifyCompleteFailed(hyperPlayer, commitFailure))
                    publishAuthFailure(channel, player.username, commitFailure)
                    completeWaitingAreaClaims(channel, LoginHandleResult.failed(commitFailure.debugSummary()))
                    return
                }
                commit.credentialToSubmit ?: preparedAuth.credentialToSubmit
            } else {
                preparedAuth.credentialToSubmit
            }
            val userUUIDHint = credential?.getBoundUserUUID()
            completeWaitingAreaClaims(
                channel,
                LoginHandleResult.success(
                    credential = credential,
                    userUUIDHint = userUUIDHint,
                )
            )

            if (success != null) {
                YggdrasilDebug.log {
                    "玩家 ${player.username} 凭证准备完成，等待 LoginManager 完成 attach，Entry: ${success.entryId}"
                }
            }
        } catch (throwable: Throwable) {
            val message = throwable.message ?: "Yggdrasil credential submit failed"
            completeWaitingAreaClaims(
                channel,
                LoginHandleResult.failed(message)
            )
        } finally {
            runCatching { clearTransientStateAfterDispatch(player) }.onFailure { throwable ->
                YggdrasilDebug.log {
                    "[YggdrasilFlow] 清理等待区临时状态失败（玩家可能已离线）: user=${player.username}, reason=${throwable.message}"
                }
            }
        }
    }

    private fun completeWaitingAreaClaims(channel: Channel, result: LoginHandleResult) {
        waitingAreaClaimFutures.remove(channel)?.forEach { future ->
            if (!future.isDone && !future.isCancelled) {
                future.complete(result)
            }
        }
    }

    private fun publishAuthFailure(
        channel: Channel,
        username: String,
        failureReason: YggdrasilFailureReason,
    ) {
        val reasonMessage = runCatching { YggdrasilMessages.reasonText(failureReason) }
            .getOrElse { failureReason.debugSummary() }

        proxy.eventManager.fire(
            AuthenticationFailureEvent(
                userName = username,
                playerIp = getPlayerRemoteAddress(channel),
                authType = AuthenticationFailureEvent.AuthType.YGGDRASIL,
                reason = failureReason.eventReason,
                reasonMessage = reasonMessage,
                providerId = null,
                throwableSummary = failureReason.diagnosticDetail
            )
        )
    }

    private fun getPlayerRemoteAddress(channel: Channel): String {
        val remoteAddress = channel.remoteAddress()
        val hostAddress = (remoteAddress as? InetSocketAddress)?.address?.hostAddress ?: remoteAddress.toString()
        val ipv6ScopeIdx = hostAddress.indexOf('%')
        return if (ipv6ScopeIdx == -1) hostAddress else hostAddress.substring(0, ipv6ScopeIdx)
    }
}

private class DirectHyperPlayerSession(
    val player: HyperZonePlayer
) : LoginHandleSession {
    override fun originalName(): String = player.logLabel

    override fun hasAttachedUser(): Boolean = player.hasAttachedUser()


    override fun sendMessage(message: Component) {
        player.sendMessage(message)
    }
}

