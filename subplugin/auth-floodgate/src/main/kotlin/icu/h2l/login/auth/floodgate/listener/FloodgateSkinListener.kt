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
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.util.GameProfile
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.event.area.GameAreaEnterEvent
import icu.h2l.api.event.profile.ProfileAuthenticatedEvent
import icu.h2l.api.player.HyperZonePlayer
import org.geysermc.floodgate.api.FloodgateApi
import org.geysermc.floodgate.api.event.FloodgateEventBus
import org.geysermc.floodgate.api.event.FloodgateSubscriber
import org.geysermc.floodgate.api.event.skin.SkinApplyEvent
import org.geysermc.floodgate.api.player.FloodgatePlayer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

/**
 * Floodgate 基岩版皮肤接入（方案 A + B 的协作入口）。
 *
 * 背景：
 * - Geyser 在 Java 登录完成后上传 Bedrock 皮肤，Floodgate 的 `VelocitySkinApplier`
 *   会把它写入代理玩家 `GameProfile` 的 `textures` 属性，并触发 `SkinApplyEvent`；
 * - HZL 会重建/转发档案，且 `profile-skin` 原先只处理 Yggdrasil 的 `ProfileAuthenticatedEvent`；
 * - 当 HZL 改写了代理玩家 UUID（如默认 HZL 身份）或皮肤到达较晚时，Floodgate 的 applier
 *   可能找不到玩家或事件晚于转发。
 *
 * 本监听器：
 * 1. 订阅 Floodgate `SkinApplyEvent`，把皮肤纹理以 [ProfileAuthenticatedEvent] 送入 HZL
 *    `profile-skin` 管线（缓存/信任/注入，对应方案 B）；
 * 2. 兜底读取 FloodgatePlayer 的 `skin_uploaded` 属性（覆盖 applier 未命中玩家/事件未触发
 *    的情况），并在进入游戏区后短暂重试；
 * 3. 同步写入代理玩家 `GameProfile.properties`，让 HZL 后续 `getApplyGameProfile` 合并保留纹理
 *    （对应方案 A）。
 */
class FloodgateSkinListener(
    private val api: HyperZoneApi,
    private val floodgateApi: FloodgateApi,
    private val logger: Logger = Logger.getLogger("hzl-auth-floodgate"),
) {
    private val processedSkinValues = ConcurrentHashMap<UUID, String>()
    private val scheduledCheckPlayers = ConcurrentHashMap.newKeySet<UUID>()
    private var eventBus: FloodgateEventBus? = null
    private var subscriber: FloodgateSubscriber<SkinApplyEvent>? = null

    fun register() {
        val bus = runCatching { floodgateApi.eventBus }.getOrElse { throwable ->
            logger.warning("Floodgate 事件总线不可用，跳过 SkinApplyEvent 订阅（将使用 skin_uploaded 属性兜底）：${throwable.message}")
            return
        }
        eventBus = bus
        subscriber = runCatching {
            bus.subscribe<SkinApplyEvent, FloodgateSubscriber<SkinApplyEvent>>(
                SkinApplyEvent::class.java,
            ) { event -> handleSkinApply(event) }
        }.onFailure { throwable ->
            logger.warning("订阅 Floodgate SkinApplyEvent 失败：${throwable.message}")
        }.getOrNull()
    }

    @Subscribe
    fun onGameAreaEnter(event: GameAreaEnterEvent) {
        val hyperPlayer = event.hyperZonePlayer
        val floodgatePlayer = findFloodgatePlayer(hyperPlayer) ?: return
        applySkinIfAvailable(hyperPlayer, floodgatePlayer)
        schedulePropertyChecks(hyperPlayer, floodgatePlayer)
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        val hyperPlayer = runCatching { api.hyperZonePlayers.getByPlayerOrNull(event.player) }.getOrNull()
        val loginUuid = hyperPlayer?.loginIdentity?.uuid ?: event.player.uniqueId
        processedSkinValues.remove(loginUuid)
        scheduledCheckPlayers.remove(loginUuid)
    }

    @Subscribe
    fun onShutdown(@Suppress("UNUSED_PARAMETER") event: ProxyShutdownEvent) {
        val bus = eventBus
        val sub = subscriber
        if (bus != null && sub != null) {
            runCatching { bus.unsubscribe(sub) }
        }
        subscriber = null
        eventBus = null
    }

    internal fun handleSkinApply(event: SkinApplyEvent) {
        if (event.isCancelled) {
            return
        }
        val floodgatePlayer = event.player()
        val skin = event.newSkin()
        val hyperPlayer = findHyperPlayer(floodgatePlayer) ?: return
        applySkin(hyperPlayer, skin.value(), skin.signature())
    }

    internal fun applySkinIfAvailable(hyperPlayer: HyperZonePlayer, floodgatePlayer: FloodgatePlayer) {
        if (floodgatePlayer.isLinked) {
            // 与 Floodgate 默认行为一致：已绑定 Java 账号的玩家保留 Java 皮肤。
            return
        }
        val skin = readUploadedSkin(floodgatePlayer) ?: return
        applySkin(hyperPlayer, skin.value(), skin.signature())
    }

    private fun applySkin(hyperPlayer: HyperZonePlayer, value: String, signature: String?) {
        if (value.isBlank() || signature.isNullOrBlank()) {
            return
        }
        val loginUuid = hyperPlayer.loginIdentity.uuid
        val skinKey = "$value|$signature"
        if (processedSkinValues.put(loginUuid, skinKey) == skinKey) {
            return
        }

        // 1) 同步代理玩家档案属性：HZL 后续 getApplyGameProfile 会合并保留该 textures。
        writeProxyPlayerTextures(hyperPlayer, value, signature)

        // 2) 送入 profile-skin 管线（缓存 / 受信任上游纹理 / 晚到更新广播）。
        val activeIdentity = hyperPlayer.activeInGameProfile
        val profile = GameProfile(
            activeIdentity?.uuid ?: hyperPlayer.loginIdentity.uuid,
            activeIdentity?.name ?: hyperPlayer.loginIdentity.name,
            listOf(GameProfile.Property("textures", value, signature)),
        )
        val profileEvent = ProfileAuthenticatedEvent(
            hyperZonePlayer = hyperPlayer,
            authenticatedProfile = profile,
            entryId = ENTRY_ID,
            serverUrl = SERVER_URL,
        )
        runCatching {
            api.proxy.eventManager.fire(profileEvent).join()
        }.onFailure { throwable ->
            logger.warning("Floodgate 皮肤事件派发失败 player=${hyperPlayer.logLabel}: ${throwable.message}")
        }
    }

    private fun writeProxyPlayerTextures(hyperPlayer: HyperZonePlayer, value: String, signature: String) {
        runCatching {
            val proxyPlayer = hyperPlayer.getProxyPlayerOrNull() ?: return
            val properties = proxyPlayer.gameProfile.properties
                .filterNot { it.name.equals("textures", ignoreCase = true) }
                .toMutableList()
            properties.add(GameProfile.Property("textures", value, signature))
            proxyPlayer.setGameProfileProperties(properties)
        }.onFailure { throwable ->
            logger.warning("写入 Floodgate 皮肤属性失败 player=${hyperPlayer.logLabel}: ${throwable.message}")
        }
    }

    /**
     * 皮肤上传发生在 Java 登录完成后；若进入游戏区时仍未拿到，短暂轮询 `skin_uploaded` 属性。
     */
    private fun schedulePropertyChecks(hyperPlayer: HyperZonePlayer, floodgatePlayer: FloodgatePlayer) {
        val loginUuid = hyperPlayer.loginIdentity.uuid
        if (!scheduledCheckPlayers.add(loginUuid)) {
            return
        }
        val floodgateUuid = floodgatePlayer.correctUniqueId
        listOf(500L, 1500L, 3000L, 5000L).forEach { delayMillis ->
            runCatching {
                api.proxy.scheduler.buildTask(api, Runnable {
                    if (hyperPlayer.getProxyPlayerOrNull()?.isActive != true) {
                        return@Runnable
                    }
                    val latest = runCatching { floodgateApi.getPlayer(floodgateUuid) }.getOrNull() ?: return@Runnable
                    applySkinIfAvailable(hyperPlayer, latest)
                }).delay(delayMillis, TimeUnit.MILLISECONDS).schedule()
            }.onFailure { throwable ->
                logger.warning("调度 Floodgate 皮肤兜底检查失败：${throwable.message}")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readUploadedSkin(floodgatePlayer: FloodgatePlayer): SkinApplyEvent.SkinData? {
        val raw = runCatching { floodgatePlayer.getProperty<Any?>(SKIN_UPLOADED_PROPERTY) }.getOrNull() ?: return null
        val skin = raw as? SkinApplyEvent.SkinData ?: return null
        if (skin.value().isBlank() || skin.signature().isBlank()) {
            return null
        }
        return skin
    }

    private fun findFloodgatePlayer(hyperPlayer: HyperZonePlayer): FloodgatePlayer? {
        val loginUuid = hyperPlayer.loginIdentity.uuid
        return runCatching { floodgateApi.getPlayer(loginUuid) }.getOrNull()
            ?: runCatching {
                floodgateApi.players.firstOrNull { it.correctUniqueId == loginUuid }
            }.getOrNull()
    }

    private fun findHyperPlayer(floodgatePlayer: FloodgatePlayer): HyperZonePlayer? {
        val correctUuid = floodgatePlayer.correctUniqueId
        runCatching {
            api.proxy.getPlayer(correctUuid).orElse(null)?.let { api.hyperZonePlayers.getByPlayerOrNull(it) }
        }.getOrNull()?.let { return it }

        // HZL 可能已把代理玩家 UUID 替换为 IGP UUID；按连接初始登录身份（Floodgate UUID）匹配。
        return api.proxy.allPlayers.asSequence()
            .mapNotNull { player -> runCatching { api.hyperZonePlayers.getByPlayerOrNull(player) }.getOrNull() }
            .firstOrNull { it.loginIdentity.uuid == correctUuid }
    }

    private companion object {
        const val ENTRY_ID = "floodgate"
        const val SERVER_URL = "floodgate"
        const val SKIN_UPLOADED_PROPERTY = "skin_uploaded"
    }
}
