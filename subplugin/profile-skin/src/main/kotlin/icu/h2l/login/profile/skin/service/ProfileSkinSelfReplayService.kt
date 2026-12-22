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

package icu.h2l.login.profile.skin.service

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.player.configuration.PlayerFinishConfigurationEvent
import com.velocitypowered.api.network.ProtocolVersion
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.util.GameProfile
import icu.h2l.login.profile.skin.event.ProfileSkinPreprocessEvent
import icu.h2l.login.profile.skin.config.ProfileSkinDebug
import icu.h2l.api.log.error
import icu.h2l.api.log.warn
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.player.PlayerGameModeTracker
import icu.h2l.login.profile.skin.data.ProfileSkinTextures
import io.netty.channel.EventLoop
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

// ── MinecraftConnection 反射工具（避免直接 import ConnectedPlayer）─────────────

internal val connectionFieldCache = java.util.concurrent.ConcurrentHashMap<Class<*>, java.lang.reflect.Field>()

/**
 * 从 [Player] 实例中反射获取内部 `MinecraftConnection` 对象。
 * 结果按类型缓存，避免重复查找。
 */
internal fun Player.minecraftConnection(): Any {
    val field = connectionFieldCache.getOrPut(javaClass) {
        generateSequence<Class<*>>(javaClass) { it.superclass }
            .firstNotNullOfOrNull { cls ->
                runCatching { cls.getDeclaredField("connection").also { it.isAccessible = true } }.getOrNull()
            } ?: error("Cannot find 'connection' field in ${javaClass.name}")
    }
    return field.get(this)
}

internal fun Any.mcIsClosed(): Boolean =
    javaClass.getMethod("isClosed").invoke(this) as Boolean

internal fun Any.mcEventLoop(): EventLoop =
    javaClass.getMethod("eventLoop").invoke(this) as EventLoop

internal fun Any.mcWrite(packet: Any) {
    javaClass.getMethod("write", Any::class.java).invoke(this, packet)
}

// ─────────────────────────────────────────────────────────────────────────────

private class SelfSkinReplayState {
    val selfAddPlayerSent = AtomicBoolean(false)
    val latestTextures = AtomicReference<ProfileSkinTextures?>(null)
}

class ProfileSkinSelfReplayService(
    private val playerAccessor: HyperZonePlayerAccessor,
    private val runtimeCache: ProfileSkinRuntimeCache
) {
    private val replayStates = ConcurrentHashMap<HyperZonePlayer, SelfSkinReplayState>()

    @Subscribe(priority = (Short.MIN_VALUE + 1).toShort())
    fun onProfileSkinPreprocess(event: ProfileSkinPreprocessEvent) {
        /**
         * 这里的职责仅限于“保存第一次拿到的上游材质”。
         *
         * 注意：
         * 1. 不在这里改写 `ProfileSkinPreprocessEvent.textures`；
         * 2. 不在这里做 profile 缓存回退；
         * 3. 不把这里当成通用皮肤决策入口，只把最初拿到的材质快照下来，供后续 self replay 使用。
         */
        val textures = event.textures ?: return
        if (textures.value.isBlank()) {
            return
        }

        val state = stateFor(event.hyperZonePlayer)
        state.latestTextures.compareAndSet(null, textures)
    }

    @Subscribe(priority = Short.MIN_VALUE)
    fun onProfileSkinPreprocessInitialSend(event: ProfileSkinPreprocessEvent) {
        if (!event.hyperZonePlayer.hasAttachedUser()) {
            return
        }

        val state = replayStates[event.hyperZonePlayer] ?: return
        val textures = state.latestTextures.get()?.takeIf(::canReplayTextures) ?: return
        if (state.selfAddPlayerSent.get()) {
            return
        }

        val player = event.hyperZonePlayer.getProxyPlayerOrNull() ?: return
        sendSelfAddPlayer(
            hyperZonePlayer = event.hyperZonePlayer,
            player = player,
            textures = textures,
            forceReplay = false,
            failureLabel = "Preprocess",
            state = state,
        )
    }

    @Subscribe
    fun onPlayerFinishConfiguration(event: PlayerFinishConfigurationEvent) {
        val hyperZonePlayer = runCatching {
            playerAccessor.getByPlayer(event.player())
        }.getOrNull() ?: return
        val player = event.player()
        val connection = runCatching { player.minecraftConnection() }.getOrNull() ?: return
        // 延迟到目标服 JoinGame/PlayerInfo 之后执行，确保 PlayerGameModeTracker 已拿到真实游戏模式；
        // 否则 ADD_PLAYER 默认 gameMode=0 会把旁观模式覆盖成生存，导致旁观无法穿墙。
        connection.mcEventLoop().schedule({
            if (!player.isActive || connection.mcIsClosed()) return@schedule
            val state = stateFor(hyperZonePlayer)
            val textures = resolveReplayTextures(
                hyperZonePlayer,
                preferredTextures = state.latestTextures.get()
            ) ?: return@schedule
            state.latestTextures.set(textures)

            sendSelfAddPlayer(
                hyperZonePlayer = hyperZonePlayer,
                player = player,
                textures = textures,
                forceReplay = true,
                failureLabel = "Post-configuration replay",
                state = state,
            )
        }, SELF_REPLAY_DELAY_MILLIS, TimeUnit.MILLISECONDS)
    }

    /**
     * 晚到皮肤（网易原始皮肤 / Floodgate 晚到）写入后，若玩家已经进入 PLAY，立即回放一次本人
     * 玩家列表皮肤，覆盖 CONFIGURATION 阶段错过 self replay 的情况。
     */
    fun replaySelf(hyperZonePlayer: HyperZonePlayer) {
        val player = hyperZonePlayer.getProxyPlayerOrNull() ?: return
        val connection = runCatching { player.minecraftConnection() }.getOrNull() ?: return
        connection.mcEventLoop().execute {
            if (!player.isActive || connection.mcIsClosed()) {
                return@execute
            }
            val state = stateFor(hyperZonePlayer)
            val textures = resolveReplayTextures(hyperZonePlayer, state.latestTextures.get()) ?: return@execute
            state.latestTextures.set(textures)
            sendSelfAddPlayer(
                hyperZonePlayer = hyperZonePlayer,
                player = player,
                textures = textures,
                forceReplay = true,
                failureLabel = "Late skin replay",
                state = state,
            )
        }
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        runCatching { playerAccessor.getByPlayer(event.player) }
            .getOrNull()?.let { replayStates.remove(it) }
    }

    private fun stateFor(hyperZonePlayer: HyperZonePlayer): SelfSkinReplayState =
        replayStates.computeIfAbsent(hyperZonePlayer) { SelfSkinReplayState() }

    private companion object {
        private const val SELF_REPLAY_DELAY_MILLIS: Long = 100L
    }

    private fun resolveReplayTextures(
        hyperZonePlayer: HyperZonePlayer,
        preferredTextures: ProfileSkinTextures?,
    ): ProfileSkinTextures? {
        val preferred = preferredTextures?.takeIf(::canReplayTextures)
        if (preferred != null) return preferred

        // 只读会话内存缓存，避免在事件回调里同步查数据库；预取由 attach 阶段异步完成。
        val cached = runtimeCache.get(hyperZonePlayer)?.takeIf(::canReplayTextures) ?: return null
        ProfileSkinDebug.log {
            "[ProfileSkinFlow] self replay fallback to runtime cached textures: player=${hyperZonePlayer.logLabel}, valueLength=${cached.value.length}, signed=${cached.isSigned}"
        }
        return cached
    }

    private fun canReplayTextures(textures: ProfileSkinTextures): Boolean =
        textures.value.isNotBlank() && textures.toPropertyOrNull() != null

    private fun sendSelfAddPlayer(
        hyperZonePlayer: HyperZonePlayer,
        player: Player,
        textures: ProfileSkinTextures,
        forceReplay: Boolean,
        failureLabel: String,
        state: SelfSkinReplayState,
    ) {
        if (!forceReplay && state.selfAddPlayerSent.get()) return

        val connection = runCatching { player.minecraftConnection() }.getOrNull() ?: return
        if (!player.isActive || connection.mcIsClosed()) return

        val property = textures.toPropertyOrNull() ?: run {
            warn {
                "[ProfileSkinFlow] $failureLabel self ADD_PLAYER skipped due to incomplete textures: player=${hyperZonePlayer.logLabel}, valueLength=${textures.value.length}, signed=${textures.isSigned}"
            }
            return
        }

        if (!forceReplay && !state.selfAddPlayerSent.compareAndSet(false, true)) return

        // 必须与客户端实际收到的登录成功包 uuid/name 严格一致；
        // 阻塞认证流程会在 attach 后使用活动 InGameProfile，桥接流程使用 loginIdentity。
        val loginSuccessIdentity = hyperZonePlayer.loginSuccessIdentity
        val replayProfile = GameProfile(
            loginSuccessIdentity.uuid,
            loginSuccessIdentity.name,
            listOf(property),
        )

        connection.mcEventLoop().execute {
            try {
                if (!player.isActive || connection.mcIsClosed()) {
                    if (!forceReplay) state.selfAddPlayerSent.set(false)
                    return@execute
                }
                val gameMode = PlayerGameModeTracker.gameModeFor(player) ?: 0
                SelfPlayerInfoSkinSender.sendAddPlayer(player, replayProfile, connection, gameMode)
                state.selfAddPlayerSent.set(true)
            } catch (throwable: Throwable) {
                if (!forceReplay) state.selfAddPlayerSent.set(false)
                error(throwable) {
                    "$failureLabel self ADD_PLAYER failed for player=${hyperZonePlayer.logLabel}: ${throwable.message}"
                }
            }
        }
    }
}

private object SelfPlayerInfoSkinSender {
    /**
     * @param connection 已通过反射获取的 MinecraftConnection 实例
     */
    fun sendAddPlayer(player: Player, profile: GameProfile, connection: Any, gameMode: Int) {
        val protocolVersion = player.protocolVersion
        when {
            protocolVersion.noLessThan(ProtocolVersion.MINECRAFT_1_19_3) ->
                connection.mcWrite(ProfileSkinPlayerInfoPackets.modernUpsert(profile, gameMode))

            protocolVersion.noLessThan(ProtocolVersion.MINECRAFT_1_8) ->
                connection.mcWrite(ProfileSkinPlayerInfoPackets.legacyAdd(profile, gameMode))

            else -> ProfileSkinDebug.log {
                "[ProfileSkinFlow] self ADD_PLAYER skipped: unsupported protocol for skin properties, player=${player.username}, protocol=$protocolVersion"
            }
        }
    }
}
