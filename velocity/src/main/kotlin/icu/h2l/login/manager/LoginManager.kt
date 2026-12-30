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

package icu.h2l.login.manager

import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.db.User
import icu.h2l.api.db.InGameProfileCandidate
import icu.h2l.api.event.area.PlayerAreaTransitionReason
import icu.h2l.api.event.auth.LoginClaim
import icu.h2l.api.event.auth.LoginHandleContext
import icu.h2l.api.event.auth.LoginHandleRequestEvent
import icu.h2l.api.event.auth.LoginHandleResult
import icu.h2l.api.event.auth.LoginHandleSession
import icu.h2l.api.event.vServer.VServerAuthStartEvent
import icu.h2l.api.log.warn
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.getChannel
import icu.h2l.api.profile.HyperZoneCredentialFlow
import icu.h2l.api.profile.CredentialChannelRegistryProvider
import icu.h2l.api.profile.HyperZoneCredential
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.api.profile.InGameProfileConflictException
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.listener.PlayerAreaLifecycleListener
import icu.h2l.login.listener.WaitingAreaEntryHint
import icu.h2l.login.message.MessageKeys
import icu.h2l.login.player.VelocityHyperZonePlayer
import icu.h2l.login.util.DuplicateLoginPolicy
import icu.h2l.login.util.debugOutPreTrace
import io.netty.channel.Channel
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
class LoginManager(
    private val server: ProxyServer,
    private val userService: HyperZoneUserService,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val claimExecutor: Executor = defaultClaimExecutor(),
) : HyperZoneCredentialFlow {
    private val credentialsByChannel = ConcurrentHashMap<Channel, HyperZoneCredential>()
    private val readyTransitionOwners = ConcurrentHashMap<UUID, VelocityHyperZonePlayer>()
    private val notifiedReadyPlayers = ConcurrentHashMap.newKeySet<VelocityHyperZonePlayer>()
    private val lastReadyConflictPlayerIds = ConcurrentHashMap<VelocityHyperZonePlayer, Set<UUID>>()

    override fun submitCredential(player: HyperZonePlayer, credential: HyperZoneCredential) {
        submitCredentialByChannel(resolveChannel(player), credential)
        (player as? VelocityHyperZonePlayer)?.bindSubmittedCredential(credential)
    }

    override fun replaceCredential(player: HyperZonePlayer, oldChannelId: String, credential: HyperZoneCredential) {
        val channel = resolveChannel(player)
        val existing = credentialsByChannel[channel]
            ?: throw IllegalStateException("玩家 ${player.logLabel} 当前没有可替换凭证")
        if (existing.channelId != oldChannelId) {
            throw IllegalStateException("玩家 ${player.logLabel} 当前凭证渠道与期望不一致: expected=$oldChannelId actual=${existing.channelId}")
        }
        requireRegisteredCredentialChannel(credential)
        credentialsByChannel[channel] = credential
        (player as? VelocityHyperZonePlayer)?.bindSubmittedCredential(credential)
    }

    override fun getSubmittedCredentials(player: HyperZonePlayer): List<HyperZoneCredential> {
        val channel = resolveChannel(player)
        return credentialsByChannel[channel]?.let(::listOf).orEmpty()
    }

    override fun clearCredentials(player: HyperZonePlayer) {
        (player as? VelocityHyperZonePlayer)?.clearSubmittedCredential()
        resolveChannelOrNull(player)?.let(::clearLoginSessionByChannel)
    }

    fun clearCredentialsByChannel(channel: Channel) {
        clearLoginSessionByChannel(channel)
    }

    private fun clearLoginSessionByChannel(channel: Channel) {
        credentialsByChannel.remove(channel)
    }

    override fun overVerify(player: HyperZonePlayer) {
        if (HyperZoneLoginMain.getCoreConfig().debug.slowTest.enabled) {
            player.sendMessage(
                HyperZoneLoginMain.getInstance().messageService.render(
                    player,
                    MessageKeys.Over.BLOCKED_BY_SLOW_TEST,
                )
            )
            return
        }
        overVerifyInternal(player, userUUIDHint = null)
    }

    /**
     * 慢测试模式下由等待区 `/over` 命令显式触发的最终验证入口。
     *
     * 该入口绕过慢测试对外部 `overVerify` 调用的屏蔽，只允许核心 `/over` 使用。
     */
    fun overVerifyBySlowTestCommand(player: HyperZonePlayer) {
        overVerifyInternal(player, userUUIDHint = null)
    }

    private fun overVerifyInternal(player: HyperZonePlayer, userUUIDHint: UUID?) {
        if (userService.getAttachedUser(player) != null) {
            onUserAttached(player)
            return
        }

        var resolvedUser = userService.resolveAuthenticatedUser(player)
        if (resolvedUser == null && userUUIDHint != null) {
            if (!userService.canResolveUser(userUUIDHint)) {
                throw IllegalStateException(
                    "登录 claim 提供了 userUUIDHint=$userUUIDHint，但该 User 不存在且凭证未绑定任何 User"
                )
            }
            resolvedUser = userService.resolveUser(userUUIDHint)
        } else if (resolvedUser != null && userUUIDHint != null && resolvedUser.id != userUUIDHint) {
            throw IllegalStateException(
                "登录 claim 提供的 userUUIDHint=$userUUIDHint 与凭证解析出的 User ${resolvedUser.id} 不一致"
            )
        }
        if (resolvedUser == null) {
            markWaitingAreaEntryHint(player, WaitingAreaEntryHint.VERIFIED_UNBOUND)
            player.sendMessage(HyperZoneLoginMain.getInstance().messageService.render(player, MessageKeys.Player.VERIFIED_UNBOUND))
            return
        }

        val attachedUser = try {
            attachUser(player, resolvedUser.id)
        } catch (throwable: InGameProfileConflictException) {
            markWaitingAreaEntryHint(player, WaitingAreaEntryHint.VERIFIED_UNBOUND)
            player.sendMessage(
                HyperZoneLoginMain.getInstance().messageService.render(
                    player,
                    MessageKeys.Player.INGAME_PROFILE_CONFLICT,
                    HyperZoneMessagePlaceholder.text("reason", throwable.conflictReason),
                )
            )
            throw throwable
        }
        if (attachedUser == null) {
            markWaitingAreaEntryHint(player, WaitingAreaEntryHint.VERIFIED_UNBOUND)
            player.sendMessage(HyperZoneLoginMain.getInstance().messageService.render(player, MessageKeys.Player.VERIFIED_UNBOUND))
        }
    }

    private fun markWaitingAreaEntryHint(player: HyperZonePlayer, hint: WaitingAreaEntryHint) {
        player.getProxyPlayerOrNull()?.let { proxyPlayer ->
            PlayerAreaLifecycleListener.markWaitingAreaEntryHint(proxyPlayer, hint)
        }
    }

//    和login的区别是 这个会尝试离开等待区
    /**
     * 登录编排：从凭证内部推导游戏内身份，按 UUID 查找；不存在才创建，
     * 已存在则直接复用，不校验本次渠道名称是否与记录一致。
     *
     * 本方法不读取、不修改 Credential；凭证与游戏内身份保持分离。
     */
    fun attachUser(player: HyperZonePlayer, userUUID: UUID): User? {
        attachInGameProfileIfNeeded(player, userUUID)
        return userService.attachUser(player, userUUID)?.also { onUserAttached(player) }
    }

    /**
     * 登录时按 UUID 查找游戏内身份；只有查不到时才构造候选并创建。
     *
     * 查询阶段只使用明确 UUID，不构造候选、不生成隐式键。
     */
    private fun attachInGameProfileIfNeeded(player: HyperZonePlayer, userUUID: UUID) {
        val channel = resolveChannelOrNull(player) ?: return
        val credential = credentialsByChannel[channel] ?: return
        val name = player.registrationName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: credential.getRegistrationName()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return
        val uuid = credential.getSuggestedGameUuid() ?: userService.defaultGameUuid(name)

        val existing = userService.findInGameProfileByUuid(uuid)
        if (existing != null) {
            if (existing.userUUID != userUUID) {
                warn {
                    "游戏内 UUID $uuid 已属于其他 User: ${existing.userUUID}，当前登录 User=$userUUID，跳过 InGameProfile 写入"
                }
                return
            }
            // 渠道姓名变更：同一 UUID 的已有身份跟随最新渠道用户名同步（敏感冲突抛给上层提示）。
            if (existing.name != name) {
                userService.updateInGameProfileName(existing.id, name)
            }
            return
        }

        val candidate = InGameProfileCandidate(
            channel = credential.channelId,
            name = name,
            uuid = uuid,
        )
        userService.createInGameProfile(userUUID, candidate)
    }

    fun onUserAttached(player: HyperZonePlayer) {
        val velocityPlayer = player as? VelocityHyperZonePlayer ?: return
        runCatching {
            tryLeaveWaiting(velocityPlayer)
        }.onFailure { throwable ->
            HyperZoneLoginMain.getInstance().logger.warn(
                "登录 attach 后等待区放行流程失败: player=${velocityPlayer.logLabel}, reason=${throwable.message}",
                throwable,
            )
            debugOutPreTrace {
                "loginManager.onUserAttached transition failed player=${velocityPlayer.logLabel} reason=${throwable.message}"
            }
        }
    }

    override fun resetVerify(player: HyperZonePlayer) {
        clearCredentials(player)
        if (player is VelocityHyperZonePlayer) {
            // 回到未验证状态：同时解除已 attach 的 User 会话缓存，避免“凭证已清空但仍视为已 attach”。
            HyperZoneLoginMain.getInstance().userService.clear(player)
            resetTransientLoginState(player)
        }
    }

    /**
     * 玩家断开连接时清理与该会话绑定的所有临时登录状态，避免集合随连接增长而泄漏。
     */
    fun onPlayerDisconnected(player: HyperZonePlayer) {
        val velocityPlayer = player as? VelocityHyperZonePlayer ?: return
        resetTransientLoginState(velocityPlayer)
        readyTransitionOwners.entries.removeIf { it.value === velocityPlayer }
    }

    private fun resetTransientLoginState(player: VelocityHyperZonePlayer) {
        notifiedReadyPlayers.remove(player)
        lastReadyConflictPlayerIds.remove(player)
        readyTransitionOwners.entries.removeIf { it.value === player }
    }

    private fun tryLeaveWaiting(hyperPlayer: VelocityHyperZonePlayer) {
        debugOutPreTrace {
            "loginManager.tryLeaveWaiting player=${hyperPlayer.logLabel} attachedUser=${hyperPlayer.hasAttachedUser()} proxyBound=${hyperPlayer.getProxyPlayerOrNull() != null}"
        }

        if (!hyperPlayer.hasAttachedUser()) {
            return
        }

        val player = hyperPlayer.getProxyPlayerOrNull() ?: return
        val main = HyperZoneLoginMain.getInstance()
        val attachedUserId = userService.getAttachedUser(hyperPlayer)?.id ?: return

        val duplicateLoginPolicy = DuplicateLoginPolicy.fromConfiguration(main.proxy.configuration)
        val transitionOwner = readyTransitionOwners.putIfAbsent(attachedUserId, hyperPlayer)
        val transitionConflict = transitionOwner?.takeIf { it !== hyperPlayer }

        try {
            val sameUserOnline = server.allPlayers.asSequence()
                .mapNotNull { onlinePlayer ->
                    val otherHyperPlayer = HyperZonePlayerManager.getByPlayerOrNull(onlinePlayer) ?: return@mapNotNull null
                    if (otherHyperPlayer === hyperPlayer) {
                        return@mapNotNull null
                    }
                    if (userService.getAttachedUser(otherHyperPlayer)?.id != attachedUserId) {
                        return@mapNotNull null
                    }
                    otherHyperPlayer
                }
                .toList()

            val onlineConflicts = if (duplicateLoginPolicy.kickExisting) {
                // 顶号开启时，同一 HZL User（含绑定的其他渠道账号）的所有在线会话都视为冲突目标；
                // 不再区分“仍在等待区准备中”的会话，避免绑定的账号占用时无法被顶号。
                sameUserOnline
            } else {
                sameUserOnline.filter { otherHyperPlayer ->
                    val onlinePlayer = otherHyperPlayer.getProxyPlayerOrNull() ?: return@filter false
                    val isStillInWaitingArea = main.serverAdapter?.isPlayerInWaitingArea(onlinePlayer) == true
                    !isStillInWaitingArea || notifiedReadyPlayers.contains(otherHyperPlayer)
                }
            }

            val conflictingPlayers = buildList {
                transitionConflict?.let(::add)
                onlineConflicts.forEach { other ->
                    if (none { it === other }) add(other)
                }
            }

            if (conflictingPlayers.isNotEmpty()) {
                if (!tryKickConflictingSessions(hyperPlayer, conflictingPlayers, duplicateLoginPolicy)) {
                    notifyUserConflict(hyperPlayer, conflictingPlayers)
                    return
                }
                // 若之前的放行占用者正好是本次被顶掉的会话，则接管占用权。
                if (transitionConflict != null) {
                    readyTransitionOwners.remove(attachedUserId, transitionConflict)
                    val currentOwner = readyTransitionOwners.putIfAbsent(attachedUserId, hyperPlayer)
                    if (currentOwner != null && currentOwner !== hyperPlayer) {
                        notifyUserConflict(hyperPlayer, listOf(currentOwner))
                        return
                    }
                }
            }

            lastReadyConflictPlayerIds.remove(hyperPlayer)
            if (!notifiedReadyPlayers.add(hyperPlayer)) {
                return
            }

            try {
                PlayerAreaLifecycleListener.markWaitingAreaLeavePending(player, PlayerAreaTransitionReason.VERIFIED)
                main.serverAdapter?.onVerified(player)
            } catch (throwable: Throwable) {
                // 放行流程失败时撤销“已通知”标记，允许后续重试（例如 /hzl re 或再次 attach 触发）。
                notifiedReadyPlayers.remove(hyperPlayer)
                throw throwable
            }
        } finally {
            readyTransitionOwners.remove(attachedUserId, hyperPlayer)
        }
    }

    /**
     * 按 Velocity / Velocity-CTD 的重复登录策略尝试顶掉旧会话。
     *
     * @return true 表示旧会话已按策略踢出，调用方可以继续放行新会话；
     *         false 表示策略不允许顶号（未开启或 check-ip 不匹配），应继续拦截新会话。
     */
    private fun tryKickConflictingSessions(
        hyperPlayer: VelocityHyperZonePlayer,
        conflictingPlayers: List<VelocityHyperZonePlayer>,
        policy: DuplicateLoginPolicy,
    ): Boolean {
        if (!policy.kickExisting) {
            return false
        }
        val newIp = remoteAddressKey(hyperPlayer)
        val existingIps = conflictingPlayers.map(::remoteAddressKey)
        if (!policy.canKickExisting(newIp, existingIps)) {
            return false
        }

        val messageService = HyperZoneLoginMain.getInstance().messageService
        conflictingPlayers.forEach { conflicting ->
            if (conflicting === hyperPlayer) {
                return@forEach
            }
            val proxyPlayer = conflicting.getProxyPlayerOrNull() ?: return@forEach
            if (!proxyPlayer.isActive) {
                return@forEach
            }
            val reason = messageService.render(conflicting, MessageKeys.Player.PROFILE_CONFLICT_KICKED)
            proxyPlayer.disconnect(reason)
        }
        return true
    }

    private fun remoteAddressKey(player: VelocityHyperZonePlayer): String? {
        val proxyPlayer = player.getProxyPlayerOrNull() ?: return null
        val remoteAddress = runCatching { proxyPlayer.remoteAddress }.getOrNull() ?: return null
        val host = remoteAddress.address?.hostAddress ?: remoteAddress.hostString
        return host.substringBefore('%')
    }

    private fun notifyUserConflict(player: VelocityHyperZonePlayer, conflictingPlayers: List<VelocityHyperZonePlayer>) {
        val conflictPlayerIds = conflictingPlayers.asSequence()
            .filter { it !== player }
            .mapNotNull { it.userUUID }
            .toSet()
        if (conflictPlayerIds.isEmpty()) {
            return
        }

        val previousConflictPlayerIds = lastReadyConflictPlayerIds.put(player, conflictPlayerIds)
        if (previousConflictPlayerIds == conflictPlayerIds) {
            return
        }

        val messageService = HyperZoneLoginMain.getInstance().messageService
        player.sendMessage(messageService.render(player, MessageKeys.Player.PROFILE_CONFLICT_SELF))
        conflictingPlayers.forEach { conflictingPlayer ->
            if (conflictingPlayer === player) {
                return@forEach
            }
            conflictingPlayer.sendMessage(
                messageService.render(
                    conflictingPlayer,
                    MessageKeys.Player.PROFILE_CONFLICT_OTHER
                )
            )
        }
    }

    data class ModuleFailure(
        val moduleId: String,
        val reason: String
    )

    enum class Status {
        SUCCESS,
        ALREADY_VERIFIED,
        NO_CLAIMS,
        ALL_FAILED,
        TIMEOUT,
        INTERNAL_ERROR
    }

    data class Result(
        val status: Status,
        val winnerModuleId: String? = null,
        val failures: List<ModuleFailure> = emptyList(),
        val reason: String? = null,
    )

    fun dispatch(
        proxyPlayer: Player,
        hyperZonePlayer: VelocityHyperZonePlayer,
        metadata: Map<String, String> = emptyMap(),
    ): CompletableFuture<Result> {
        if (hyperZonePlayer.hasAttachedUser()) {
            return CompletableFuture.completedFuture(Result(status = Status.ALREADY_VERIFIED))
        }

        val output = CompletableFuture<Result>()
        val startEvent = VServerAuthStartEvent(proxyPlayer, hyperZonePlayer)
        val startFuture = runCatching { server.eventManager.fire(startEvent) }.getOrNull()
        if (startFuture == null) {
            fireLoginHandleRequest(output, proxyPlayer, hyperZonePlayer, metadata)
        } else {
            startFuture.whenComplete { _, startThrowable ->
                if (startThrowable != null) {
                    HyperZoneLoginMain.getInstance().logger.warn(
                        "VServerAuthStartEvent 监听器执行失败: player=${hyperZonePlayer.logLabel}, reason=${startThrowable.message}",
                        startThrowable,
                    )
                }
                fireLoginHandleRequest(output, proxyPlayer, hyperZonePlayer, metadata)
            }
        }
        return output
    }

    private fun fireLoginHandleRequest(
        output: CompletableFuture<Result>,
        proxyPlayer: Player,
        hyperZonePlayer: VelocityHyperZonePlayer,
        metadata: Map<String, String>,
    ) {
        val requestEvent = LoginHandleRequestEvent(proxyPlayer, hyperZonePlayer, metadata)
        server.eventManager.fire(requestEvent).whenComplete { _, eventThrowable ->
            if (eventThrowable != null) {
                output.complete(
                    Result(
                        status = Status.INTERNAL_ERROR,
                        reason = eventThrowable.message ?: "login handle request event failed",
                    )
                )
                return@whenComplete
            }

            val claims = requestEvent.claims()
            if (claims.isEmpty()) {
                output.complete(Result(status = Status.NO_CLAIMS))
                return@whenComplete
            }

            runClaims(output, proxyPlayer, hyperZonePlayer, metadata, claims)
        }
    }

    private fun runClaims(
        output: CompletableFuture<Result>,
        proxyPlayer: Player,
        hyperZonePlayer: VelocityHyperZonePlayer,
        metadata: Map<String, String>,
        claims: List<LoginClaim>,
    ) {
        val completed = AtomicBoolean(false)
        val remaining = AtomicInteger(claims.size)
        val failures = CopyOnWriteArrayList<ModuleFailure>()
        val cancelSignal = CompletableFuture<Void>()
        val runningTasks = CopyOnWriteArrayList<Pair<String, CompletableFuture<LoginHandleResult>>>()
        val playerChannel = proxyPlayer.getChannel()

        fun completeOnce(result: Result) {
            if (!completed.compareAndSet(false, true)) {
                return
            }
            cancelSignal.complete(null)
            runningTasks.forEach { (_, future) -> future.cancel(true) }
            output.complete(result)
        }

        CompletableFuture.delayedExecutor(timeoutMillis, TimeUnit.MILLISECONDS).execute {
            if (completed.compareAndSet(false, true)) {
                cancelSignal.complete(null)
                runningTasks.forEach { (_, future) -> future.cancel(true) }
                output.complete(
                    Result(
                        status = Status.TIMEOUT,
                        failures = failures.toList(),
                        reason = "login dispatch timeout after ${timeoutMillis}ms"
                    )
                )
            }
        }

        val startedClaims = claims.map { claim ->
            val claimFuture = try {
                claim.handler.handle(
                    LoginHandleContext(
                        proxyPlayer = proxyPlayer,
                        session = VelocityLoginHandleSession(hyperZonePlayer),
                        metadata = metadata,
                        cancelSignal = cancelSignal,
                    )
                )
            } catch (throwable: Throwable) {
                CompletableFuture.completedFuture(
                    LoginHandleResult.failed(throwable.message ?: "claim threw exception")
                )
            }
            runningTasks += claim.moduleId to claimFuture
            claim to claimFuture
        }

        startedClaims.forEach { (claim, claimFuture) ->
            claimFuture.whenComplete { result, throwable ->
                claimExecutor.execute {
                if (completed.get()) {
                    return@execute
                }

                if (throwable != null) {
                    failures += ModuleFailure(claim.moduleId, throwable.message ?: "claim future failed")
                    if (remaining.decrementAndGet() == 0) {
                        completeOnce(
                            Result(
                                status = Status.ALL_FAILED,
                                failures = failures.toList(),
                                reason = "all claims failed"
                            )
                        )
                    }
                    return@execute
                }

                val handledResult = result ?: LoginHandleResult.failed("claim completed without result")
                if (handledResult.success) {
                    if (hyperZonePlayer.hasAttachedUser()) {
                        completeOnce(Result(status = Status.SUCCESS, winnerModuleId = claim.moduleId))
                        return@execute
                    }

                    val credential = handledResult.credential
                    if (credential == null) {
                        failures += ModuleFailure(claim.moduleId, "claim succeeded without credential")
                        if (remaining.decrementAndGet() == 0) {
                            completeOnce(
                                Result(
                                    status = Status.ALL_FAILED,
                                    failures = failures.toList(),
                                    reason = "all claims failed"
                                )
                            )
                        }
                        return@execute
                    }

                    val submitThrowable = runCatching {
                        submitClaimedCredential(hyperZonePlayer, playerChannel, credential)
                    }.exceptionOrNull()
                    if (submitThrowable != null) {
                        failures += ModuleFailure(
                            claim.moduleId,
                            "manager submitCredential failed: ${submitThrowable.message ?: "unknown error"}"
                        )
                        if (remaining.decrementAndGet() == 0) {
                            completeOnce(
                                Result(
                                    status = Status.ALL_FAILED,
                                    failures = failures.toList(),
                                    reason = "all claims failed"
                                )
                            )
                        }
                        return@execute
                    }

                    val verifyThrowable = runCatching {
                        overVerifyInternal(hyperZonePlayer, handledResult.userUUIDHint)
                    }.exceptionOrNull()
                    if (verifyThrowable != null) {
                        if (verifyThrowable !is InGameProfileConflictException) {
                            clearCredentialsByChannel(playerChannel)
                        }
                        failures += ModuleFailure(
                            claim.moduleId,
                            "manager overVerify failed: ${verifyThrowable.message ?: "unknown error"}"
                        )
                    } else if (hyperZonePlayer.hasAttachedUser()) {
                        completeOnce(Result(status = Status.SUCCESS, winnerModuleId = claim.moduleId))
                        return@execute
                    } else {
                        // 认证成功但凭证尚未绑定任何 User（例如名称/UUID 冲突导致无法建档）：
                        // 保留已提交凭证，玩家才能继续用 /rename 或 /bindcode use 完成绑定；
                        // 后续等待区重新派发时由 submitClaimedCredential 替换为最新凭证。
                        failures += ModuleFailure(
                            claim.moduleId,
                            "claimed success but profile was not attached (unbound credential kept)"
                        )
                    }
                } else {
                    failures += ModuleFailure(claim.moduleId, handledResult.reason ?: "claim rejected")
                }

                if (remaining.decrementAndGet() == 0) {
                    completeOnce(
                        Result(
                            status = Status.ALL_FAILED,
                            failures = failures.toList(),
                            reason = "all claims failed"
                        )
                    )
                }
                }
            }
        }
    }

    /**
     * 提交 claim 返回的凭证；等待区重新派发（/rename、/hzl re、阻塞认证回落等待区）时，
     * 上一轮未绑定的同渠道凭证可能仍在会话中，此时用最新认证结果替换，避免重复提交失败。
     *
     * 跨渠道凭证仍按原逻辑拒绝，防止静默覆盖其他渠道的待绑定凭证。
     */
    private fun submitClaimedCredential(
        hyperZonePlayer: VelocityHyperZonePlayer,
        channel: Channel,
        credential: HyperZoneCredential,
    ) {
        val existing = credentialsByChannel[channel]
        if (existing == null) {
            submitCredentialByChannel(channel, credential)
        } else {
            if (existing.channelId != credential.channelId) {
                throw IllegalStateException(
                    "玩家 channel=$channel 已存在凭证 ${existing.channelId}，必须先替换后再提交"
                )
            }
            requireRegisteredCredentialChannel(credential)
            credentialsByChannel[channel] = credential
        }
        hyperZonePlayer.bindSubmittedCredential(credential)
    }

    private fun submitCredentialByChannel(channel: Channel, credential: HyperZoneCredential) {
        requireRegisteredCredentialChannel(credential)
        val existing = credentialsByChannel[channel]
        if (existing != null) {
            throw IllegalStateException(
                "玩家 channel=$channel 已存在凭证 ${existing.channelId}，必须先替换后再提交"
            )
        }
        credentialsByChannel[channel] = credential
    }

    /**
     * 校验凭证渠道已在 `CredentialChannelRegistry` 注册，防止模块使用未声明/拼错的渠道 ID。
     */
    private fun requireRegisteredCredentialChannel(credential: HyperZoneCredential) {
        val registry = CredentialChannelRegistryProvider.getOrNull() ?: return
        val channelId = credential.channelId.trim()
        if (channelId.isEmpty()) {
            throw IllegalStateException("凭证渠道 ID 不能为空: ${credential.javaClass.name}")
        }
        if (!registry.isRegistered(channelId)) {
            throw IllegalStateException(
                "凭证渠道未注册: '$channelId'；请确认对应认证模块已启用并注册了该渠道"
            )
        }
    }


    private fun resolveChannel(player: HyperZonePlayer): Channel {
        return resolveChannelOrNull(player)
            ?: throw IllegalStateException("玩家 ${player.logLabel} 当前未绑定 Proxy Player，无法定位 channel")
    }

    private fun resolveChannelOrNull(player: HyperZonePlayer): Channel? {
        return player.getProxyPlayerOrNull()?.getChannel()
    }

    fun close() {
        (claimExecutor as java.util.concurrent.ExecutorService).shutdownNow()
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 12_000

        private fun defaultClaimExecutor(): Executor {
            val counter = AtomicInteger(0)
            return Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "hzl-login-claims-${counter.incrementAndGet()}").apply {
                    isDaemon = true
                }
            }
        }
    }
}

private class VelocityLoginHandleSession(
    private val player: VelocityHyperZonePlayer
) : LoginHandleSession {
    override fun originalName(): String = player.logLabel

    override fun hasAttachedUser(): Boolean = player.hasAttachedUser()


    override fun sendMessage(message: net.kyori.adventure.text.Component) {
        player.sendMessage(message)
    }
}

