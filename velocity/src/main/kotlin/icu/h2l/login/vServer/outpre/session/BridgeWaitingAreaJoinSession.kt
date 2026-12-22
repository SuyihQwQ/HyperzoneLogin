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

package icu.h2l.login.vServer.outpre.session

import com.velocitypowered.proxy.connection.backend.VelocityServerConnection
import com.velocitypowered.proxy.connection.client.ConnectedPlayer
import com.velocitypowered.proxy.protocol.StateRegistry
import icu.h2l.api.event.connection.ResolveLoginSuccessIdentityEvent
import icu.h2l.api.log.HyperZoneLogApi
import icu.h2l.api.log.error
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.player.LoginSuccessIdentityHintRegistry
import icu.h2l.api.player.getChannel
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.inject.network.NettyReflectionHelper
import icu.h2l.login.message.MessageKeys
import icu.h2l.login.player.VelocityHyperZonePlayer
import icu.h2l.login.reflect.VelocityInternalAccess
import icu.h2l.login.vServer.outpre.OutPreBackendBridge
import icu.h2l.login.vServer.outpre.OutPreState
import icu.h2l.login.vServer.outpre.OutPreVServerAuth
import icu.h2l.login.vServer.outpre.handler.OutPreAuthSessionHandler
import icu.h2l.login.vServer.outpre.handler.bridge.OutPreClientBridgeSessionHandler
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.apache.logging.log4j.LogManager
import java.util.concurrent.atomic.AtomicBoolean

private val logger = LogManager.getLogger(BridgeWaitingAreaJoinSession::class.java)

/**
 * 等待区桥接模式的初始登录流程。
 *
 * 客户端一进入 outpre 阶段就发送登录成功，随后通过自定义 bridge 接入真实认证服；
 * 认证完成后再恢复 Velocity 的正式登录收尾并放行到目标服。
 */
internal class BridgeWaitingAreaJoinSession(
    override val player: ConnectedPlayer,
    override val hyperPlayer: VelocityHyperZonePlayer,
    override val handler: OutPreAuthSessionHandler,
    override val state: OutPreState,
    private val shouldPublishAuthStartAfterJoin: Boolean,
) : OutPreInitialJoinSession, OutPreBackendBridge.Callback {

    @Volatile
    private var boundOwner: OutPreVServerAuth? = null

    @Volatile
    private var _bridge: OutPreBackendBridge? = null

    @Volatile
    private var velocityServerConnection: VelocityServerConnection? = null

    private val bridgeStarted = AtomicBoolean(false)

    override fun destroy() {
        _bridge?.disconnect()
        _bridge = null
    }

    override fun onLoginActivated(owner: OutPreVServerAuth) {
        if (hyperPlayer.hasAttachedUser()) {
            // 已 attach 的玩家仍需完成认证服桥接；进服后直接放行。
            state.inAuthHold = false
            state.verifiedExitPending = true
            owner.trace(
                "beginInitialJoin bridge-already-attached channel=${player.getChannel().id()} player=${player.username} ${
                    owner.describeState(state)
                }"
            )
        } else {
            owner.trace(
                "beginInitialJoin bridge-waiting-auth-client channel=${player.getChannel().id()} player=${player.username} ${
                    owner.describeState(state)
                }"
            )
        }
        // 等待区模式需要客户端先进入 CONFIG/PLAY 才能桥接到认证服。
        // 发送 success 前允许认证模块为已绑定档案的玩家预解析正式身份（如离线账号绑定到其他 UUID 档案），
        // 避免客户端登录身份与 attach 后的活动 IGP 不一致。
        resolveLoginSuccessIdentity(owner)
        handler.sendLoginSuccess()
    }

    /**
     * 在等待区桥接流程写出登录成功包之前确定客户端协议身份。
     *
     * - 已经 attach 的玩家（例如某些重连/回落场景）直接使用活动 IGP；
     * - 否则触发 [ResolveLoginSuccessIdentityEvent]，由认证模块在“已绑定档案”时提供正式身份；
     * - 未解析时保持默认的 loginIdentity。
     */
    private fun resolveLoginSuccessIdentity(owner: OutPreVServerAuth) {
        if (hyperPlayer.hasLoginSuccessBeenSent()) {
            return
        }
        val active = hyperPlayer.activeInGameProfile
        if (hyperPlayer.hasAttachedUser() && active != null) {
            val identity = ClientLoginIdentity(active.name, active.uuid)
            if (identity.uuid != hyperPlayer.loginIdentity.uuid || identity.name != hyperPlayer.loginIdentity.name) {
                hyperPlayer.markLoginSuccessIdentity(identity)
                owner.trace(
                    "bridge.resolve-identity attached channel=${player.getChannel().id()} player=${player.username} name=${identity.name} uuid=${identity.uuid}"
                )
            }
            return
        }

        val loginIdentity = hyperPlayer.loginIdentity
        // 身份不一致重连后的短期提示优先：覆盖离线 /rename 等无法按原登录名查绑定的场景。
        LoginSuccessIdentityHintRegistry.peek(loginIdentity.uuid)?.let { hinted ->
            if (hinted.uuid != loginIdentity.uuid || hinted.name != loginIdentity.name) {
                hyperPlayer.markLoginSuccessIdentity(hinted)
                owner.trace(
                    "bridge.resolve-identity hint channel=${player.getChannel().id()} player=${player.username} name=${hinted.name} uuid=${hinted.uuid}"
                )
                return
            }
        }
        val event = ResolveLoginSuccessIdentityEvent(hyperPlayer, loginIdentity)
        runCatching {
            handler.server.eventManager.fire(event).join()
        }.onFailure { throwable ->
            owner.trace(
                "bridge.resolve-identity failed channel=${player.getChannel().id()} player=${player.username} reason=${throwable.message}"
            )
        }
        val resolved = event.resolvedIdentity ?: return
        if (resolved.uuid == loginIdentity.uuid && resolved.name == loginIdentity.name) {
            return
        }
        hyperPlayer.markLoginSuccessIdentity(resolved)
        owner.trace(
            "bridge.resolve-identity resolved channel=${player.getChannel().id()} player=${player.username} name=${resolved.name} uuid=${resolved.uuid}"
        )
    }

    override fun onClientLoginCompleted(owner: OutPreVServerAuth) {
        if (!bridgeStarted.compareAndSet(false, true)) {
            return
        }
        boundOwner = owner
        val bridge = owner.createBridge(player).also { _bridge = it }
        velocityServerConnection = bridge.serverConnection
        player.connection.eventLoop().execute {
            NettyReflectionHelper.setConnectionInFlight(player, bridge.serverConnection)
            handler.mcConnection.setActiveSessionHandler(
                if (handler.supportConfig) StateRegistry.CONFIG else StateRegistry.LOGIN,
                OutPreClientBridgeSessionHandler(player, bridge, handler.supportConfig)
            )
            bridge.bindSession(this)
            owner.trace(
                "beginInitialJoin connect-bridge channel=${player.getChannel().id()} player=${player.username} ${
                    owner.describeState(state)
                }"
            )
            bridge.connect().whenCompleteAsync({ _, throwable ->
                if (throwable != null) {
                    error(throwable) { "OutPreBridge connect failed: ${throwable.message}" }
                    val messages = HyperZoneLoginMain.getInstance().messageService
                    owner.clearInitialSession(player.getChannel(), state)
                    hyperPlayer.resumeMessageDelivery()
                    player.sendMessage(
                        messages.render(
                            player,
                            MessageKeys.BackendAuth.ENTER_FAILED_EXCEPTION,
                            HyperZoneMessagePlaceholder.text(
                                "reason",
                                throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName,
                            ),
                        )
                    )
                    player.disconnect(messages.render(player, MessageKeys.BackendAuth.AUTH_BACKEND_CONNECT_FAILED))
                    return@whenCompleteAsync
                }
            }, player.connection.eventLoop())
        }
    }

    override fun onJoined() {
        val serverConn = velocityServerConnection ?: return
        NettyReflectionHelper.setConnectionInFlight(player, null)
        VelocityInternalAccess.setConnectedServer(player, serverConn)
        serverConn.completeJoin()
        boundOwner?.let { onAuthServerJoined(it) }
    }

    override fun release(owner: OutPreVServerAuth, preferredTargetServerName: String?) {
        owner.closeInitialSession(player)
        val clientHandler = handler.mcConnection.activeSessionHandler as? OutPreClientBridgeSessionHandler
            ?: throw IllegalStateException("no Required clientHandler for bridge release")
        clientHandler.releaseToVelocity(handler.server) {
            handler.onReleased(preferredTargetServerName)
        }
    }

    override fun onDisconnected(reason: String?) {
        val owner = boundOwner ?: return
        val wasPresent = owner.clearInitialSession(player.getChannel(), state)
        if (player.isActive) {
            val disconnectMessage = if (reason != null) {
                Component.text(reason, NamedTextColor.RED)
            } else {
                HyperZoneLoginMain.getInstance().messageService.render(
                    player,
                    MessageKeys.BackendAuth.BRIDGE_DISCONNECTED,
                )
            }
            player.disconnect(disconnectMessage)
        }
        if (wasPresent) {
            logger.warn(
                "OutPre initial backend bridge disconnected before verification: player={}, reason={}",
                player.username,
                reason
            )
        }
    }

    override fun onVerified(owner: OutPreVServerAuth) {
        if (!state.hasConnectedToAuthServerOnce) {
            state.verifiedExitPending = true
            owner.trace(
                "outpre.onVerified deferred-until-auth-join channel=${player.getChannel().id()} player=${player.username} ${
                    owner.describeState(state)
                }"
            )
            return
        }
        finishVerifiedFlow(owner)
    }

    override fun onAuthServerJoined(owner: OutPreVServerAuth) {
        state.hasConnectedToAuthServerOnce = true
        owner.trace(
            "outpre.onAuthServerJoined channel=${player.getChannel().id()} player=${player.username} attachedUser=${hyperPlayer.hasAttachedUser()} ${
                owner.describeState(state)
            }"
        )
        hyperPlayer.resumeMessageDelivery()
        if (shouldPublishAuthStartAfterJoin) {
            owner.publishAuthStartEvent(player, hyperPlayer, state, "onAuthServerJoined")
        }
        owner.publishWaitingAreaJoinEvent(player, hyperPlayer)

        if (state.verifiedExitPending) {
            state.verifiedExitPending = false
            owner.trace(
                "outpre.onAuthServerJoined consume-verifiedExitPending channel=${player.getChannel().id()} player=${player.username} ${
                    owner.describeState(state)
                }"
            )
            finishVerifiedFlow(owner)
        }
    }

    private fun finishVerifiedFlow(owner: OutPreVServerAuth) {
        // 若客户端登录身份（success 已发出）与 attach 后的活动 IGP 不一致，不能直接转发：
        // 客户端实体 UUID 与服务端不一致会导致 tab 同名双条目、旁观无法穿墙；安排重连以应用正式身份。
        if (owner.reconnectForIdentityMismatch(player, hyperPlayer)) {
            return
        }
        handler.finalizeVerifiedLogin(state.returnTargetServerName)
            .thenRunAsync({
                // 等待区模式在桥接前已经触发过 PostLogin，这里可以立即完成 CTD finalizeLogin。
                handler.finishRegisteredLogin()
                owner.runWhenFloodgateSkinReady(player, hyperPlayer) {
                    release(owner, state.returnTargetServerName)
                }
            }, player.getChannel().eventLoop())
            .exceptionally { throwable ->
                owner.trace(
                    "outpre.onVerified finalize-failed channel=${player.getChannel().id()} player=${player.username} reason=${throwable.message}"
                )
                null
            }
    }
}
