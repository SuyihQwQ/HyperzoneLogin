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

package icu.h2l.login.inject.network.netty.replacer

import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.util.GameProfile
import com.velocitypowered.proxy.config.VelocityConfiguration
import com.velocitypowered.proxy.connection.MinecraftConnection
import com.velocitypowered.proxy.connection.PlayerDataForwarding
import com.velocitypowered.proxy.connection.client.ConnectedPlayer
import com.velocitypowered.proxy.protocol.ProtocolUtils
import com.velocitypowered.proxy.protocol.packet.HandshakePacket
import com.velocitypowered.proxy.protocol.packet.LoginPluginResponsePacket
import com.velocitypowered.proxy.protocol.packet.ServerLoginPacket
import icu.h2l.api.event.profile.LoginProfileReplaceEvent
import icu.h2l.api.log.error
import icu.h2l.api.log.info
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.manager.HyperZonePlayerManager
import icu.h2l.login.util.ForwardingMode
import icu.h2l.login.util.buildForwardingHandshakeAddress
import icu.h2l.login.util.debugNetworkRewrite
import icu.h2l.login.util.effectiveForwardingMode
import icu.h2l.login.util.hasSemanticGameProfileDifference
import icu.h2l.login.util.isModernForwarding
import icu.h2l.login.util.resolveForwardedPlayerIp
import icu.h2l.login.util.resolveRequestedForwardingVersionFromResponse
import icu.h2l.login.vServer.limbo.LimboVServer
import io.netty.buffer.ByteBuf
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise

internal fun shouldRewriteLoginProfile(currentProfile: GameProfile, expectedProfile: GameProfile): Boolean {
    return hasSemanticGameProfileDifference(expectedProfile, currentProfile)
}

private const val FORGE_CLIENT_PROPERTY = "forgeClient"

/**
 * Velocity 的 LegacyForgeConnectionType#addGameProfileTokensIfRequired 只在传入 mode == LEGACY 时
 * 给 GameProfile 加 forgeClient=true 属性。HZL 的 outpre 登录发生在目标服务器选定之前，只能按全局
 * mode 调用；这里在目标服务器已确定后按 CTD per-server mode 再校正一次。
 */
internal fun adjustLegacyForgeClientToken(profile: GameProfile, required: Boolean): GameProfile {
    val hasToken = profile.properties.any { it.name.equals(FORGE_CLIENT_PROPERTY, ignoreCase = true) }
    if (hasToken == required) return profile
    val properties = profile.properties.filterNot { it.name.equals(FORGE_CLIENT_PROPERTY, ignoreCase = true) }.toMutableList()
    if (required) {
        properties.add(GameProfile.Property(FORGE_CLIENT_PROPERTY, "true", ""))
    }
    return GameProfile(profile.id, profile.name, properties)
}

private fun isLegacyForgeConnection(player: Player): Boolean {
    val connected = player as? ConnectedPlayer ?: return false
    val connectionType = runCatching { connected.connection.type }.getOrNull() ?: return false
    return connectionType.javaClass.name == "com.velocitypowered.proxy.connection.forge.legacy.LegacyForgeConnectionType"
}

/**
 * 重写发往后端的登录档案包（事件驱动版）。
 *
 * 在首次 write 时触发 [LoginProfileReplaceEvent]，初始档案由
 * [resolveInitialForwardingProfile] 解析；监听器可修改事件中的档案并将 modified 置为 true。
 * - modified = false：说明无需补丁，立刻自移除；
 * - modified = true：使用事件中的档案替换登录阶段下发给后端的档案包，并输出替换成功日志。
 */
class LoginProfilePacketReplacer(
    private val channel: Channel
) : ChannelOutboundHandlerAdapter() {
    private lateinit var player: Player
    private lateinit var hyperPlayer: HyperZonePlayer
    private lateinit var targetServerName: String
    private lateinit var config: VelocityConfiguration
    private lateinit var forwardingMode: ForwardingMode

    /** 由事件监听器确认后的最终替换档案；仅在 initFields 成功（modified=true）后有效。 */
    private lateinit var replacedProfile: GameProfile

    private fun replaceMessage(msg: Any?): Any? {
        return when (msg) {
            is HandshakePacket -> rewriteForwardingHandshake(msg)
            is ServerLoginPacket -> {
                val replaced = genServerLogin()
                if (!isModernForwarding(forwardingMode)) retire()
                replaced
            }
            is LoginPluginResponsePacket -> {
                if (isModernForwarding(forwardingMode)) {
                    retire()
                    genLoginPluginResponse(msg)
                } else {
                    msg
                }
            }
            else -> msg
        }
    }

    /**
     * LEGACY / BUNGEEGUARD 模式的转发信息在 Handshake serverAddress 里；档案被替换后必须同步重算。
     * 原地址格式：host\0ip\0uuid\0properties-json（BungeeGuard 会额外带 token property）。
     */
    private fun rewriteForwardingHandshake(msg: HandshakePacket): HandshakePacket {
        if (forwardingMode != ForwardingMode.LEGACY && forwardingMode != ForwardingMode.BUNGEEGUARD) {
            return msg
        }
        val existing = msg.serverAddress ?: return msg
        val host = existing.substringBefore('\u0000').takeIf { it.isNotBlank() }
            ?: player.virtualHost.map { it.hostString }.orElse("")
        msg.serverAddress = buildForwardingHandshakeAddress(
            mode = forwardingMode,
            host = host,
            playerIp = resolveForwardedPlayerIp(getPlayerRemoteAddressAsString()),
            profile = replacedProfile,
            forwardingSecret = config.forwardingSecret,
        )
        return msg
    }

    private fun retire() {
        channel.pipeline().remove(this)
    }


    private fun genLoginPluginResponse(msg: LoginPluginResponsePacket): LoginPluginResponsePacket {
        if (!isModernForwarding(forwardingMode)) {
            return msg
        }

        val requestedForwardingVersion = resolveRequestedForwardingVersionFromResponse(msg.content())
        val forwardingData = PlayerDataForwarding.createForwardingData(
            config.forwardingSecret,
            resolveForwardedPlayerIp(getPlayerRemoteAddressAsString()),
            player.protocolVersion,
            replacedProfile,
            player.identifiedKey,
            requestedForwardingVersion,
        )
        return LoginPluginResponsePacket(msg.id, true, forwardingData)
    }

    private fun getPlayerRemoteAddressAsString(): String {
        val addr = player.remoteAddress.address.hostAddress
        val ipv6ScopeIdx = addr.indexOf('%')
        return if (ipv6ScopeIdx == -1) addr else addr.substring(0, ipv6ScopeIdx)
    }

    private fun genServerLogin(): ServerLoginPacket {
        // 统一使用 (String, UUID) 构造器确保 holderUuid 非 null。
        // 高版本协议（≥1.20.2，含 26.x / 1.21.x）encode 时会无条件 writeUuid(holderUuid)，
        // 若使用 (String, IdentifiedKey) 构造器则 holderUuid 为 null，导致 NPE 无法进入服务器。
        // playerKey 通过 setPlayerKey 补充设置，兼容 1.19-1.19.2 的 IdentifiedKey 序列化。
        val packet = ServerLoginPacket(replacedProfile.name, replacedProfile.id)
        player.identifiedKey?.let { packet.setPlayerKey(it) }
        return packet
    }

    /**
     * 计算本次连接应向后端转发的初始档案（供事件的 initialProfile 字段使用）。
     *
     * 仅根据玩家是否处于等待区来决定使用临时档案还是正式档案；
     * 登录服（isLoginServerTarget）的临时档案替换由 backend 模块的专用监听器负责。
     */
    private fun resolveInitialForwardingProfile(): GameProfile {
        if (!hyperPlayer.hasAttachedUser()) {
            return hyperPlayer.getTemporaryGameProfile()
        }
        return requireNotNull(hyperPlayer.getApplyGameProfile()) {
            "Formal profile is unavailable while resolving initial forwarding profile for player=${hyperPlayer.logLabel}"
        }
    }

    override fun write(ctx: ChannelHandlerContext, msg: Any?, promise: ChannelPromise?) {
        try {
            initFields(ctx) ?: run {
                super.write(ctx, msg, promise)
                return
            }

            val replaced = replaceMessage(msg)
            super.write(ctx, replaced, promise)
        } catch (t: Throwable) {
            error(t) { "LoginProfilePacketReplacer write failed: ${t.message}" }
            try {
                ctx.fireExceptionCaught(t)
            } catch (_: Throwable) {
                // ignore
            } finally {
                // 出错了也先退役，但不能吞掉原始登录包或让 promise 悬挂。
                runCatching { retire() }
            }
            super.write(ctx, msg, promise)
        }
    }

    private fun initFields(ctx: ChannelHandlerContext): Unit? {
        if (::player.isInitialized) {
            return Unit
        }

        val connection = ctx.channel().pipeline().get(MinecraftConnection::class.java) ?: return null
        val association = connection.association as? ServerConnection ?: return null
        val serverInfo = association.server.serverInfo

        // limbo 登录服无需档案替换：直接退役，避免多余的事件触发与重写计算。
        if (LimboVServer.isLimboLoginServer(serverInfo)) {
            retire()
            return null
        }

        player = association.player
        targetServerName = serverInfo.name
        hyperPlayer = HyperZonePlayerManager.getByPlayer(player)
        config = HyperZoneLoginMain.getInstance().proxy.configuration as VelocityConfiguration
        forwardingMode = effectiveForwardingMode(config, association.server)

        val legacyForgeTokenRequired = isLegacyForgeConnection(player) && forwardingMode == ForwardingMode.LEGACY
        val initialProfile = resolveInitialForwardingProfile()
        val event = LoginProfileReplaceEvent(hyperPlayer, targetServerName, initialProfile)
        HyperZoneLoginMain.getInstance().proxy.eventManager.fire(event).join()

        val candidate = if (event.modified) event.profile else initialProfile
        val adjustedProfile = adjustLegacyForgeClientToken(candidate, legacyForgeTokenRequired)
        if (!event.modified && !hasSemanticGameProfileDifference(adjustedProfile, player.gameProfile)) {
            retire()
            return null
        }

        replacedProfile = adjustedProfile
        info {
            "[LoginProfileReplace] 替换成功: server=$targetServerName name=${replacedProfile.name} uuid=${replacedProfile.id}"
        }
        return Unit
    }
}
