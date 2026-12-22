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

package icu.h2l.login.vServer.outpre

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.proxy.server.ServerInfo
import com.velocitypowered.proxy.connection.client.ConnectedPlayer
import com.velocitypowered.proxy.server.VelocityRegisteredServer
import icu.h2l.api.event.area.PlayerAreaTransitionReason
import icu.h2l.api.event.vServer.VServerJoinEvent
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.LoginSuccessIdentityHintRegistry
import icu.h2l.api.player.ProfileSkinReadinessRegistry
import icu.h2l.login.util.debugOutPreTrace
import icu.h2l.api.player.getChannel
import icu.h2l.api.vServer.HyperZoneVServerAdapter
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.listener.PlayerAreaLifecycleListener
import icu.h2l.login.manager.HyperZonePlayerManager
import icu.h2l.login.manager.LoginManager
import icu.h2l.login.message.MessageKeys
import icu.h2l.login.player.VelocityHyperZonePlayer
import icu.h2l.login.util.ConnectMessageKeys
import icu.h2l.login.util.connectPlayerToServer
import icu.h2l.login.util.resolveVelocityInitialTargetServerName
import icu.h2l.login.vServer.outpre.handler.OutPreAuthSessionHandler
import icu.h2l.login.vServer.outpre.session.OutPreInitialJoinSession
import icu.h2l.login.vServer.outpre.session.OutPreInitialJoinSessionFactory
import io.netty.channel.Channel
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.jvm.optionals.getOrNull

/**
 * outpre = 在正常 Velocity 注册前，先把客户端连接桥接到真实认证服；
 * 认证完成后再恢复真正的 Velocity 登录尾段。
 */
class OutPreVServerAuth(
    private val server: ProxyServer,
) : HyperZoneVServerAdapter {
    private val logger
        get() = HyperZoneLoginMain.getInstance().logger
    private val states = ConcurrentHashMap<Channel, OutPreState>()
    private val initialJoinSessions = ConcurrentHashMap<Channel, OutPreInitialJoinSession>()

    internal companion object {
        internal const val FLOODGATE_SKIN_WAIT_MILLIS: Long = 2_000L
        internal const val BOUND_FLOODGATE_SKIN_GRACE_MILLIS: Long = 500L
        internal const val NETEASE_SKIN_PACKET_GRACE_MILLIS: Long = 1_200L
        internal const val NETEASE_SKIN_PROCESS_TIMEOUT_MILLIS: Long = 6_000L
        private const val FLOODGATE_SKIN_POLL_MILLIS: Long = 50L
        private const val IDENTITY_RECONNECT_COOLDOWN_MILLIS: Long = 15_000L

        /**
         * 判断皮肤等待循环是否继续。
         *
         * - 已有 textures：立即放行；
         * - 网易原始皮肤（`hzl:skin`）：未收到包时只等短宽限（persona/无皮肤不会白等），
         *   收到后等待 MineSkin 完成，失败立即放行，处理最长 6s；
         * - 普通 Floodgate：等待上游写入 textures，最多默认 2s。
         */
        internal fun decideSkinWait(
            elapsedMillis: Long,
            defaultTimeoutMillis: Long,
            netease: Boolean,
            rawState: ProfileSkinReadinessRegistry.State?,
            hasTextures: Boolean,
        ): Boolean {
            if (hasTextures) {
                return false
            }
            if (netease) {
                return when (rawState) {
                    ProfileSkinReadinessRegistry.State.FAILED -> false
                    ProfileSkinReadinessRegistry.State.RECEIVED,
                    ProfileSkinReadinessRegistry.State.COMPLETED -> elapsedMillis < NETEASE_SKIN_PROCESS_TIMEOUT_MILLIS
                    null -> elapsedMillis < NETEASE_SKIN_PACKET_GRACE_MILLIS
                }
            }
            return elapsedMillis < defaultTimeoutMillis
        }
    }

    private val identityReconnectAttempts = ConcurrentHashMap<UUID, Long>()

    /**
     * 判断客户端已收到的登录成功身份与 attach 后的活动 IGP 是否不一致。
     *
     * 仅当登录成功包已发出（等待区桥接流程）时才有意义；阻塞流程会在 success 前使用活动 IGP。
     */
    internal fun hasLoginSuccessIdentityMismatch(hyperPlayer: HyperZonePlayer): Boolean {
        if (!hyperPlayer.hasLoginSuccessBeenSent()) {
            return false
        }
        val active = hyperPlayer.activeInGameProfile ?: return false
        val success = hyperPlayer.loginSuccessIdentity
        return active.uuid != success.uuid || active.name != success.name
    }

    /**
     * 判断身份不一致时是否应通过“断开重连”让下一次登录使用正式档案身份。
     *
     * - 在线玩家：仅 `struck-online-mode=true` 时下一次登录可在 success 前完成 attach（阻塞流程）；
     * - 离线玩家：下一次桥接登录会由 `ResolveLoginSuccessIdentityEvent` 预解析已绑定档案身份。
     *
     * 其他情况（如关闭 struck 的在线玩家）暂不重连，避免无法收敛的重复断开。
     */
    internal fun shouldReconnectForIdentityMismatch(hyperPlayer: HyperZonePlayer): Boolean {
        if (!hasLoginSuccessIdentityMismatch(hyperPlayer)) {
            return false
        }
        return if (hyperPlayer.isOnlinePlayer) {
            HyperZoneLoginMain.getCoreConfig().vServer.outpre.struckOnlineMode
        } else {
            true
        }
    }

    /**
     * 等待区 attach 后若发现客户端登录身份与正式 IGP 不一致，安排一次“提示并断开重连”。
     *
     * 客户端自身 UUID/name 由登录成功包固定，无法在会话内修改；若后端使用新的 IGP UUID，
     * 客户端/服务端实体 UUID 不一致会导致 tab 同名双条目与旁观无法穿墙。
     * 断开后下一次登录会在 success 前解析/attach 正式身份，从而保持一致。
     *
     * @return true 表示已接管本次放行（不要继续 release）；false 表示调用方按原流程继续。
     */
    internal fun reconnectForIdentityMismatch(
        player: ConnectedPlayer,
        hyperPlayer: HyperZonePlayer,
    ): Boolean {
        if (!shouldReconnectForIdentityMismatch(hyperPlayer)) {
            return false
        }
        val key = hyperPlayer.loginIdentity.uuid
        val now = System.currentTimeMillis()
        identityReconnectAttempts.entries.removeIf { now - it.value >= IDENTITY_RECONNECT_COOLDOWN_MILLIS }
        val previous = identityReconnectAttempts.put(key, now)
        if (previous != null && now - previous < IDENTITY_RECONNECT_COOLDOWN_MILLIS) {
            logger.warn(
                "玩家 ${player.username} 登录身份与档案身份不一致，但短时间内已重连过；为避免循环，按原流程放行: loginIdentity=$key, active=${hyperPlayer.activeInGameProfile?.uuid}"
            )
            return false
        }

        hyperPlayer.activeInGameProfile?.let { active ->
            LoginSuccessIdentityHintRegistry.remember(
                key,
                ClientLoginIdentity(active.name, active.uuid),
            )
        }
        val messages = HyperZoneLoginMain.getInstance().messageService
        val message = messages.render(player, MessageKeys.Player.IDENTITY_CHANGED_RECONNECT)
        trace(
            "outpre.identity-mismatch reconnect channel=${player.getChannel().id()} player=${player.username} loginIdentity=$key activeUuid=${hyperPlayer.activeInGameProfile?.uuid} activeName=${hyperPlayer.activeInGameProfile?.name}"
        )
        player.connection.eventLoop().schedule({
            if (!player.isActive) return@schedule
            player.sendMessage(message)
            player.connection.eventLoop().schedule({
                if (player.isActive) {
                    player.disconnect(message)
                }
            }, 600L, TimeUnit.MILLISECONDS)
        }, 250L, TimeUnit.MILLISECONDS)
        return true
    }

    private fun clearInitialSession(channel: Channel) {
        initialJoinSessions.remove(channel)?.destroy()
        states.remove(channel)
    }

    internal fun clearInitialSession(channel: Channel, state: OutPreState): Boolean {
        initialJoinSessions.remove(channel)?.destroy()
        return states.remove(channel, state)
    }

    internal fun replaceInitialSession(channel: Channel, session: OutPreInitialJoinSession) {
        val previousSession = initialJoinSessions.put(channel, session)
        if (previousSession != null && previousSession !== session) {
            previousSession.destroy()
        }
    }

    internal fun getInitialSession(player: ConnectedPlayer): OutPreInitialJoinSession? =
        initialJoinSessions[player.getChannel()]

    var registeredServer: RegisteredServer? = null
        private set

    fun init(@Suppress("UNUSED_PARAMETER") plugin: Any) {
        val authAddress = configuredAuthAddress()
            ?: throw IllegalStateException("OutPre auth endpoint is not configured")
        val proxy = server as? com.velocitypowered.proxy.VelocityServer
            ?: throw IllegalStateException("OutPre requires VelocityServer runtime")
        val authTargetLabel = configuredAuthTargetLabel()

        // 检查服务器是否已经注册，如果已经存在则直接获取，避免重复注册
        val existingServer = proxy.getServer(authTargetLabel).getOrNull()
        if (existingServer == null) {
            val outPreServerInfo = ServerInfo(authTargetLabel, authAddress)
            server.registerServer(outPreServerInfo)
            registeredServer = proxy.getServer(authTargetLabel).getOrNull()
        } else {
            registeredServer = existingServer
        }
    }

    internal fun trace(message: String) {
        debugOutPreTrace(message)
    }

    internal fun describeState(state: OutPreState?): String {
        if (state == null) {
            return "state=null"
        }
        return "state(inAuthHold=${state.inAuthHold}, hasConnectedToAuthServerOnce=${state.hasConnectedToAuthServerOnce}, verifiedExitPending=${state.verifiedExitPending}, initialFlowPending=${state.initialFlowPending}, returnTarget=${state.returnTargetServerName}, authTarget=${state.authTargetLabel})"
    }

    override fun isEnabled(): Boolean {
        return configuredAuthAddress() != null
    }

    // ---- 桥接创建 / 初始化入口 ----

    fun createBridge(player: ConnectedPlayer): OutPreBackendBridge {
        val authAddress = configuredAuthAddress()
            ?: throw IllegalStateException("OutPre auth endpoint is not configured")
        val proxy = server as? com.velocitypowered.proxy.VelocityServer
            ?: throw IllegalStateException("OutPre requires VelocityServer runtime")
        return OutPreBackendBridge(
            proxy, authAddress, player,
            registeredServer as VelocityRegisteredServer
        )
    }

    private fun shouldUseBlockingMode(hyperPlayer: VelocityHyperZonePlayer): Boolean {
        return HyperZoneLoginMain.getCoreConfig().vServer.outpre.struckOnlineMode && hyperPlayer.isOnlinePlayer
    }

    fun beginInitialJoin(
        player: ConnectedPlayer,
        handler: OutPreAuthSessionHandler,
    ) {
        val messages = HyperZoneLoginMain.getInstance().messageService
        val hyperPlayer = getHyperPlayer(player) ?: return
        trace(
            "beginInitialJoin start channel=${
                player.getChannel().id()
            } player=${player.username} attachedUser=${hyperPlayer.hasAttachedUser()}"
        )

        runCatching {
            hyperPlayer.injectProxyPlayer(player)
        }.onFailure { throwable ->
            logger.debug("outpre 绑定代理玩家跳过: ${throwable.message}")
        }

        if (configuredAuthAddress() == null) {
            player.disconnect(messages.render(player, MessageKeys.BackendAuth.MISCONFIGURED_DISCONNECT))
            return
        }

        val blocking = shouldUseBlockingMode(hyperPlayer)
        val session = OutPreInitialJoinSessionFactory.create(
            blocking = blocking,
            player = player,
            hyperPlayer = hyperPlayer,
            handler = handler,
            authTargetLabel = configuredAuthTargetLabel(),
        )
        val state = session.state
        states[player.getChannel()] = state
        initialJoinSessions[player.getChannel()] = session
        hyperPlayer.suspendMessageDelivery()
        trace(
            "beginInitialJoin state-created channel=${
                player.getChannel().id()
            } player=${player.username} blocking=$blocking ${
                describeState(state)
            }"
        )

        if (!player.isActive) {
            trace(
                "beginInitialJoin player-inactive channel=${
                    player.getChannel().id()
                } player=${player.username} clearing-initial-state"
            )
            clearInitialSession(player.getChannel(), state)
            hyperPlayer.resumeMessageDelivery()
            return
        }

        session.onLoginActivated(this)
    }

    /**
     * Floodgate/基岩版皮肤等待：Geyser 在 Java 登录完成后才上传 Bedrock 皮肤，
     * 网易基岩版还会经 `hzl:skin` 异步调用 MineSkin 生成签名纹理。若 HZL 立刻把玩家转发到后端，
     * 后端/其他 Java 客户端会先看到默认皮肤，本人也可能错过 self replay 窗口。
     *
     * 等待策略：
     * - 普通 Floodgate：等待代理玩家档案出现 `textures`，最多 [timeoutMillis]（默认 2s）；
     * - 网易基岩版：通过 [ProfileSkinReadinessRegistry] 感知 `hzl:skin` 是否已收到/处理完成，
     *   未收到时只等短宽限（persona/无皮肤不白等），收到后等 MineSkin 完成（最长 6s），失败立即放行；
     * - 无论代理 UUID 是否与登录身份一致，都按上述策略等待（皮肤写入的是当前活动身份）。
     */
    internal fun runWhenFloodgateSkinReady(
        player: ConnectedPlayer,
        hyperPlayer: HyperZonePlayer,
        timeoutMillis: Long = FLOODGATE_SKIN_WAIT_MILLIS,
        action: () -> Unit,
    ) {
        if (!shouldWaitForFloodgateSkin(player, hyperPlayer)) {
            action()
            return
        }
        val started = AtomicBoolean(false)
        val startNanos = System.nanoTime()
        val rawKey = hyperPlayer.loginIdentity.uuid
        // 代理身份与登录身份不同（已绑定其他档案/Floodgate linked Java 账号）时，
        // 普通 Floodgate 上游 applier 可能不会命中；只等短宽限，避免每次登录白等 2s。
        // 网易原始皮肤若在宽限内到达/标记，会按 NETEASE 分支继续等待 MineSkin。
        val activeMatchesLogin = hyperPlayer.activeInGameProfile?.uuid?.let {
            it == hyperPlayer.loginIdentity.uuid
        } ?: true
        val effectiveTimeoutMillis = if (activeMatchesLogin) {
            timeoutMillis
        } else {
            minOf(timeoutMillis, BOUND_FLOODGATE_SKIN_GRACE_MILLIS)
        }
        fun release() {
            if (started.compareAndSet(false, true)) {
                action()
            }
        }
        fun poll() {
            if (!player.isActive) {
                return
            }
            val rawState = ProfileSkinReadinessRegistry.state(rawKey)
            val netease = isNeteaseSkin(hyperPlayer, rawState)
            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
            val texturesReady = hasTextures(player)
            if (!decideSkinWait(elapsedMillis, effectiveTimeoutMillis, netease, rawState, texturesReady)) {
                debugOutPreTrace {
                    "outpre.skin-wait release channel=${player.getChannel().id()} player=${player.username} " +
                        "elapsedMs=$elapsedMillis netease=$netease rawState=$rawState textures=$texturesReady"
                }
                release()
                return
            }
            player.connection.eventLoop().schedule({ poll() }, FLOODGATE_SKIN_POLL_MILLIS, TimeUnit.MILLISECONDS)
        }
        player.connection.eventLoop().schedule({ poll() }, FLOODGATE_SKIN_POLL_MILLIS, TimeUnit.MILLISECONDS)
    }

    private fun shouldWaitForFloodgateSkin(player: ConnectedPlayer, hyperPlayer: HyperZonePlayer): Boolean {
        if (hasTextures(player)) {
            return false
        }
        val loginMethod = hyperPlayer.loginMethod
        return hyperPlayer.authChannelId == "floodgate" ||
            loginMethod?.kind == HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL ||
            loginMethod?.kind == HyperZoneLoginMethodKind.FLOODGATE_NETEASE
    }

    private fun isNeteaseSkin(
        hyperPlayer: HyperZonePlayer,
        rawState: ProfileSkinReadinessRegistry.State?,
    ): Boolean {
        return rawState != null ||
            hyperPlayer.loginMethod?.kind == HyperZoneLoginMethodKind.FLOODGATE_NETEASE
    }

    private fun hasTextures(player: ConnectedPlayer): Boolean {
        return player.gameProfile.properties.any { it.name.equals("textures", ignoreCase = true) }
    }

    internal fun closeInitialSession(player: ConnectedPlayer) {
        // 初始 outpre 会话已完成职责，清理映射并标记 initialFlowPending 结束。
        val session = initialJoinSessions.remove(player.getChannel()) ?: return
        session.destroy()
        session.state.initialFlowPending = false
    }

    fun resolveReleaseTarget(player: ConnectedPlayer, preferredTargetServerName: String?): RegisteredServer? {
        val authTargetLabel = states[player.getChannel()]?.authTargetLabel ?: configuredAuthTargetLabel()
        val resolvedTargetName = preferredTargetServerName
            ?.takeUnless { it.isBlank() || it.equals(authTargetLabel, ignoreCase = true) }
            ?.takeIf { server.getServer(it).isPresent }
            ?: resolveFallbackTargetServerName(player, authTargetLabel)
        return resolvedTargetName?.let { server.getServer(it).orElse(null) }
    }

    override fun reJoin(player: Player) {
        val messages = HyperZoneLoginMain.getInstance().messageService
        val hyperPlayer = getHyperPlayer(player) ?: return
        if (configuredAuthAddress() == null) {
            player.sendMessage(messages.render(player, MessageKeys.BackendAuth.NO_AUTH_SERVER))
            return
        }
        if (hyperPlayer.hasAttachedUser()) {
            player.sendMessage(messages.render(player, MessageKeys.HzlCommand.REAUTH_ALREADY_VERIFIED))
            return
        }

        val state = states[player.getChannel()]
        if (state == null || !isPlayerInWaitingArea(player)) {
            logger.warn("OutPre reJoin is not available for player outside the waiting area: player={}", player.username)
            player.sendMessage(messages.render(player, MessageKeys.HzlCommand.AUTH_FLOW_UNAVAILABLE))
            return
        }

        // 仅对仍处于等待区/初始桥接窗口内的会话重新派发认证；不再误用同步 hasAttachedUser 判断。
        publishAuthStartEvent(player, hyperPlayer, state, "outpre-rejoin")
    }

    override fun isPlayerInWaitingArea(player: Player): Boolean {
        val state = states[player.getChannel()]
        return state != null && (
                state.inAuthHold ||
                        !state.hasConnectedToAuthServerOnce ||
                        state.initialFlowPending
                )
    }

    override fun supportsProxyFallbackCommands(): Boolean {
        return true
    }

    override fun allowsProxyFallbackCommand(player: Player): Boolean {
        return states.containsKey(player.getChannel())
    }

    override fun exitWaitingArea(player: Player): Boolean {
        val state = states[player.getChannel()] ?: return false
        if (state.initialFlowPending) {
            player.disconnect(Component.translatable("disconnect.closed"))
            return true
        }

        PlayerAreaLifecycleListener.markWaitingAreaLeavePending(player, PlayerAreaTransitionReason.EXIT_REQUEST)
        return connectPlayerToServer(player, server, resolveTargetServerName(player, state), ConnectMessageKeys.EXIT)
    }

    override fun onVerified(player: Player) {
        val state = states[player.getChannel()] ?: return
        val session = initialJoinSessions[player.getChannel()]
        trace(
            "outpre.onVerified before channel=${player.getChannel().id()} player=${player.username} ${
                describeState(
                    state
                )
            }"
        )
        state.inAuthHold = false

        if (state.initialFlowPending && session != null) {
            session.onVerified(this)
            return
        }

        if (!state.hasConnectedToAuthServerOnce) {
            state.verifiedExitPending = true
            trace(
                "outpre.onVerified deferred-no-auth-join channel=${
                    player.getChannel().id()
                } player=${player.username} ${
                    describeState(
                        state
                    )
                }"
            )
            return
        }

        trace(
            "outpre.onVerified connect-verified-target channel=${player.getChannel().id()} player=${player.username} ${
                describeState(
                    state
                )
            }"
        )
        connectVerifiedPlayerToResolvedTarget(player, state)
    }

    // ---- 运行时事件 ----

    @Subscribe
    fun onServerPreConnect(event: ServerPreConnectEvent) {
        val player = event.player
        val messages = HyperZoneLoginMain.getInstance().messageService
        val state = states[player.getChannel()] ?: return
        if (!needsAuthServerProtection(state)) return

        val requestedServerName = event.originalServer.serverInfo.name
        if (rememberRequestedServerDuringAuth()) {
            state.returnTargetServerName = requestedServerName
        }

        player.sendMessage(messages.render(player, MessageKeys.BackendAuth.MUST_VERIFY_BEFORE_TRANSFER))
        event.result = ServerPreConnectEvent.ServerResult.denied()
    }

    @Subscribe
    fun onServerConnected(event: ServerPostConnectEvent) {
        val player = event.player
        val state = states[player.getChannel()] ?: return
        if (!state.inAuthHold && !state.initialFlowPending) {
            getHyperPlayer(player)?.let { hyperPlayer ->
                if (!hasLoginSuccessIdentityMismatch(hyperPlayer)) {
                    identityReconnectAttempts.remove(hyperPlayer.loginIdentity.uuid)
                    LoginSuccessIdentityHintRegistry.clear(hyperPlayer.loginIdentity.uuid)
                }
            }
            clearInitialSession(player.getChannel(), state)
        }
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        // 保留重连冷却时间戳（不随断线清除），避免身份预解析失败时无限“断开-重连”循环；
        // 正常进入目标服后由 onServerConnected 清理。
        clearInitialSession(event.player.getChannel())
    }


    // ---- 模式会话协作 ----

    /**
     * 向等待区链路广播"已经进入认证服/等待区"的加入事件。
     */
    internal fun publishWaitingAreaJoinEvent(player: Player, hyperPlayer: VelocityHyperZonePlayer) {
        server.eventManager.fire(VServerJoinEvent(player, hyperPlayer))
    }

    /**
     * 向认证模块广播“现在允许以等待区视角接管认证”的开始事件。
     */
    internal fun publishAuthStartEvent(
        player: Player,
        hyperPlayer: VelocityHyperZonePlayer,
        state: OutPreState,
        source: String
    ): CompletableFuture<LoginManager.Result> {
        val dispatchFuture = HyperZoneLoginMain.getInstance().loginManager.dispatch(
            proxyPlayer = player,
            hyperZonePlayer = hyperPlayer,
            metadata = mapOf(
                "source" to source,
                "mode" to "outpre",
                "authTarget" to state.authTargetLabel,
                "initialFlowPending" to state.initialFlowPending.toString(),
                "struck" to (!state.inAuthHold && state.hasConnectedToAuthServerOnce).toString(),
            )
        )
        dispatchFuture.whenCompleteAsync({ result, throwable ->
            if (throwable != null) {
                trace(
                    "$source login-dispatch-error channel=${player.getChannel().id()} player=${player.username} error=${throwable.message}"
                )
                return@whenCompleteAsync
            }
            val resolved = result ?: LoginManager.Result(
                status = LoginManager.Status.INTERNAL_ERROR,
                reason = "dispatch returned null"
            )
            trace(
                "$source after-login-dispatch channel=${player.getChannel().id()} player=${player.username} attachedUser=${hyperPlayer.hasAttachedUser()} result=${resolved.status} winner=${resolved.winnerModuleId} failures=${resolved.failures.size} ${describeState(state)}"
            )
        }, player.getChannel().eventLoop())
        return dispatchFuture
    }

    // ---- 目标服转发 ----

    private fun connectVerifiedPlayerToResolvedTarget(player: Player, state: OutPreState): Boolean {
        clearInitialSession(player.getChannel(), state)
        return connectPlayerToServer(player, server, resolveTargetServerName(player, state), ConnectMessageKeys.VERIFIED)
    }

    // ---- 状态 / 配置辅助 ----

    private fun needsAuthServerProtection(state: OutPreState): Boolean {
        return state.inAuthHold || !state.hasConnectedToAuthServerOnce || state.initialFlowPending
    }

    private fun getHyperPlayer(player: Player): VelocityHyperZonePlayer? {
        return HyperZonePlayerManager.getByPlayerOrNull(player)
    }

    private fun configuredAuthAddress(): java.net.InetSocketAddress? {
        return HyperZoneLoginMain.getCoreConfig().vServer.outpre.resolveOutpreAuthAddress()
    }

    private fun configuredAuthTargetLabel(): String {
        return HyperZoneLoginMain.getCoreConfig().vServer.outpre.outpreAuthTargetLabel()
    }

    private fun rememberRequestedServerDuringAuth(): Boolean {
        return HyperZoneLoginMain.getCoreConfig().vServer.rememberRequestedServerDuringAuth
    }

    private fun resolveTargetServerName(player: Player, state: OutPreState): String? =
        state.returnTargetServerName
            ?.takeUnless { it.isBlank() || it.equals(state.authTargetLabel, ignoreCase = true) }
            ?: resolveFallbackTargetServerName(player, state.authTargetLabel)

    private fun resolveFallbackTargetServerName(player: Player, authServerName: String): String? {
        return resolveVelocityInitialTargetServerName(server, player, authServerName)
    }

}
