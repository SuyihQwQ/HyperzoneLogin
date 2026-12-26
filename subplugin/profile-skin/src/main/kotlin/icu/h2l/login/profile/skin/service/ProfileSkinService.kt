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

import com.google.gson.JsonParser
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.player.configuration.PlayerFinishConfigurationEvent
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.util.GameProfile
import icu.h2l.api.event.area.GameAreaEnterEvent
import icu.h2l.api.event.profile.UserAttachedEvent
import icu.h2l.api.event.profile.ProfilePropertiesApplyEvent
import icu.h2l.api.log.error
import icu.h2l.api.log.warn
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.player.ProfileSkinReadinessRegistry
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.profile.skin.ProfileSkinMessages
import icu.h2l.login.profile.skin.config.ProfileSkinConfig
import icu.h2l.login.profile.skin.config.ProfileSkinDebug
import icu.h2l.login.profile.skin.data.ProfileSkinModel
import icu.h2l.login.profile.skin.data.ProfileSkinSource
import icu.h2l.login.profile.skin.data.ProfileSkinTextures
import icu.h2l.login.profile.skin.db.ProfileSkinCacheRecord
import icu.h2l.login.profile.skin.db.ProfileSkinCacheRepository
import icu.h2l.login.profile.skin.db.shouldSkipSave
import icu.h2l.login.profile.skin.db.shouldUseSharedCacheEntry
import icu.h2l.login.profile.skin.event.ProfileSkinPreprocessEvent
import icu.h2l.login.profile.skin.net.ProfileSkinRestorer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Suppress("UNUSED_PARAMETER")
internal fun shouldUseSourceCache(shouldForceRestoreSignedTextures: Boolean): Boolean {
    /**
     * 现在 source cache 是否可复用由数据库中的 `source_cache_eligible` 明确控制，
     * 因此即使是“上游 signed 但不可信，需要强制修复”的场景，也应该先尝试命中同源已恢复缓存，
     * 避免对 MineSkin 重复请求并触发 429。
     */
    return true
}

@Suppress("UNUSED_PARAMETER")
internal fun sanitizeFallbackTextures(
    textures: ProfileSkinTextures,
    shouldForceRestoreSignedTextures: Boolean
): ProfileSkinTextures {
    /**
     * 当上游 signed textures 不可信且 MineSkin 修复失败时，不能再构造“value 存在但 signature 为空”的半残属性，
     * 因为 Velocity 的 `GameProfile.Property` 不接受空签名。
     *
     * 这里保留最开始传入的整份 textures 作为本次会话的内存级 fallback；
     * fallback 不再写入正式 `skin_cache`，因此下次登录会重新尝试修复。
     */
    return textures
}

/**
 * 只有携带非空签名的纹理才允许写入正式 `skin_cache`。
 *
 * 未签名纹理无法构造 Velocity `GameProfile.Property`，持久化它们既不能注入也不能复用；
 * fallback 结果（包括未签名或未受信任签名）只保留在本次会话内存中，下次登录重试修复。
 */
internal fun isFormalCacheEligible(textures: ProfileSkinTextures): Boolean {
    return textures.isSigned
}

class ProfileSkinService(
    private val config: ProfileSkinConfig,
    private val cacheRepository: ProfileSkinCacheRepository,
    private val bindingService: ProfileSkinBindingService,
    private val runtimeCache: ProfileSkinRuntimeCache,
    private val restorer: ProfileSkinRestorer,
    private val userService: HyperZoneUserService,
    private val playerAccessor: HyperZonePlayerAccessor,
    private val updateBroadcaster: ProfileSkinUpdateBroadcaster? = null,
    private val selfReplayService: ProfileSkinSelfReplayService? = null,
) {
    private val pendingSkinBindings = ConcurrentHashMap<HyperZonePlayer, UUID>()
    private val playersWithSkinProcessingPrompt = ConcurrentHashMap.newKeySet<HyperZonePlayer>()
    private val processedRawSkinKeys = ConcurrentHashMap<HyperZonePlayer, String>()
    private val pendingRawSkinBroadcasts = ConcurrentHashMap.newKeySet<HyperZonePlayer>()
    private val pendingLateSkinBroadcasts = ConcurrentHashMap.newKeySet<HyperZonePlayer>()
    private val rawSkinExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "profile-skin-netease").apply { isDaemon = true }
    }

    @Subscribe
    fun onPreprocess(event: ProfileSkinPreprocessEvent) {
        // Floodgate/Bedrock 皮肤可能在玩家进入游戏区后才到达；这类晚到更新不向玩家刷“处理中”提示，
        // 而是缓存纹理并向在线玩家广播更新。
        val lateFloodgateUpdate = isFloodgateEntry(event.entryId) && event.hyperZonePlayer.hasAttachedUser()
        if (!lateFloodgateUpdate) {
            notifyProcessingStarted(event.hyperZonePlayer)
        }

        val upstreamTextures = event.textures ?: extractTextures(event.authenticatedProfile)
        val source = (event.source ?: extractSkinSource(upstreamTextures))?.normalized()
        val sourceHash = source?.let(::sourceHash)
        val trustedSignedEntry = isTrustedSignedEntry(event.entryId)
        val trustedUpstreamTextures = upstreamTextures?.takeIf {
            it.isSigned && config.preferUpstreamSignedTextures && trustedSignedEntry
        }
        val shouldForceRestoreSignedTextures = upstreamTextures?.isSigned == true && !trustedSignedEntry
        val restoreSource = source?.takeIf {
            shouldForceRestoreSignedTextures || config.restoreUnsignedTextures
        }

        if (trustedUpstreamTextures != null) {
            runtimeCache.markResolved(event.hyperZonePlayer, trustedUpstreamTextures)
            val persisted = persistEligibleCacheEntry(source, trustedUpstreamTextures, sourceHash)
            if (persisted != null) {
                rememberPendingSkin(event.hyperZonePlayer, persisted.skinId, "trusted signed upstream")
                logSaveResult(persisted, source, sourceHash, "trusted signed upstream")
            } else {
                warn {
                    "[ProfileSkinFlow] preprocess trusted upstream cache persistence failed; textures stay in memory only: player=${event.hyperZonePlayer.logLabel}, entry=${event.entryId}, source=${
                        describeSource(source)
                    }"
                }
            }
            event.textures = trustedUpstreamTextures
            if (lateFloodgateUpdate) {
                scheduleLateSkinBroadcast(event.hyperZonePlayer)
            } else {
                notifyProcessingReady(event.hyperZonePlayer)
            }
            return
        }

        if (upstreamTextures?.isSigned == true && !trustedSignedEntry) {
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] preprocess signed upstream not trusted: player=${event.hyperZonePlayer.logLabel}, entry=${event.entryId}, source=${
                    describeSource(source)
                }"
            }
        }

        if (restoreSource != null) {
            if (shouldUseSourceCache(shouldForceRestoreSignedTextures) && sourceHash != null) {
                val cached = findSourceCacheSafely(sourceHash)
                if (cached != null) {
                    runtimeCache.markResolved(event.hyperZonePlayer, cached.textures)
                    rememberPendingSkin(event.hyperZonePlayer, cached.skinId, "source cache hit")
                    ProfileSkinDebug.log {
                        "[ProfileSkinFlow] source cache hit: skin=${cached.skinId}, player=${event.hyperZonePlayer.logLabel}, sourceHash=${
                            shortHash(sourceHash)
                        }, source=${describeSource(source)}"
                    }
                    event.textures = cached.textures
                    if (lateFloodgateUpdate) {
                        scheduleLateSkinBroadcast(event.hyperZonePlayer)
                    } else {
                        notifyProcessingReady(event.hyperZonePlayer)
                    }
                    return
                }
            }

            runCatching {
                restorer.restore(restoreSource)
            }.onSuccess { restored ->
                runtimeCache.markResolved(event.hyperZonePlayer, restored)
                val persisted = persistEligibleCacheEntry(source, restored, sourceHash)
                if (persisted != null) {
                    rememberPendingSkin(event.hyperZonePlayer, persisted.skinId, "restored textures")
                    logSaveResult(persisted, source, sourceHash, "restored textures")
                } else {
                    warn {
                        "[ProfileSkinFlow] preprocess restored cache persistence failed; textures stay in memory only: player=${event.hyperZonePlayer.logLabel}, entry=${event.entryId}, source=${
                            describeSource(source)
                        }"
                    }
                }
                event.textures = restored
                if (lateFloodgateUpdate) {
                    scheduleLateSkinBroadcast(event.hyperZonePlayer)
                } else {
                    notifyProcessingReady(event.hyperZonePlayer)
                }
                return
            }.onFailure { throwable ->
                error(throwable) {
                    "User skin restore failed for player=${event.hyperZonePlayer.logLabel}, entry=${event.entryId}: ${throwable.message}"
                }
            }
        } else {
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] preprocess restore skipped: player=${event.hyperZonePlayer.logLabel}, entry=${event.entryId}, source=${
                    describeSource(source)
                }, reason=${describeRestoreSkipReason(source, shouldForceRestoreSignedTextures)}"
            }
        }

        if (upstreamTextures != null) {
            val fallbackTextures = sanitizeFallbackTextures(upstreamTextures, shouldForceRestoreSignedTextures)
            if (shouldForceRestoreSignedTextures && fallbackTextures.isSigned) {
                warn {
                    "[ProfileSkinFlow] preprocess fallback uses original untrusted signed textures after restore failure: player=${event.hyperZonePlayer.logLabel}, entry=${event.entryId}, source=${
                        describeSource(source)
                    }, persisted=false"
                }
            }
            // fallback 不写入 skin_cache / skin_profile：未签名纹理不可注入，未受信任纹理下次登录需重试修复。
            runtimeCache.markResolved(event.hyperZonePlayer, fallbackTextures)
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] preprocess fallback kept in memory only: player=${event.hyperZonePlayer.logLabel}, entry=${event.entryId}, source=${
                    describeSource(source)
                }, signed=${fallbackTextures.isSigned}"
            }
            event.textures = fallbackTextures
            if (lateFloodgateUpdate) {
                scheduleLateSkinBroadcast(event.hyperZonePlayer)
            } else {
                notifyProcessingReadyWithFallback(event.hyperZonePlayer)
            }
        } else {
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] preprocess finished without textures: player=${event.hyperZonePlayer.logLabel}, entry=${event.entryId}, source=${
                    describeSource(source)
                }"
            }
            if (!lateFloodgateUpdate) {
                notifyNoSkin(event.hyperZonePlayer)
            }
        }
    }

    /**
     * 接收 GeyserNetease 的 `hzl:skin` 原始 PNG（网易登录链不能被 Floodgate Global API 校验），
     * 用 HZL 自己的 MineSkin 客户端生成 signed textures 后走正常缓存/晚到广播链路。
     */
    fun acceptRawBedrockSkinAsync(hyperZonePlayer: HyperZonePlayer, pngBytes: ByteArray, model: String) {
        rawSkinExecutor.execute {
            runCatching { acceptRawBedrockSkin(hyperZonePlayer, pngBytes, model) }.onFailure { throwable ->
                ProfileSkinReadinessRegistry.markFailed(hyperZonePlayer.loginIdentity.uuid)
                warn {
                    "[ProfileSkinFlow] raw NetEase skin failed: player=${hyperZonePlayer.logLabel}, reason=${throwable.message}"
                }
            }
        }
    }

    internal fun acceptRawBedrockSkin(hyperZonePlayer: HyperZonePlayer, pngBytes: ByteArray, model: String) {
        if (pngBytes.isEmpty()) return
        ProfileSkinReadinessRegistry.markReceived(hyperZonePlayer.loginIdentity.uuid)
        val normalized = ProfileSkinModel.normalize(model)
        val digest = MessageDigest.getInstance("SHA-256").digest(pngBytes)
            .joinToString("") { "%02x".format(it) }
        val source = ProfileSkinSource("hzl-netease-skin://$digest", normalized)
        val sourceHash = sourceHash(source)
        ProfileSkinDebug.log {
            "[ProfileSkinFlow] raw NetEase skin accepted: player=${hyperZonePlayer.logLabel}, model=$normalized, pngBytes=${pngBytes.size}, sourceHash=${shortHash(sourceHash)}"
        }
        if (processedRawSkinKeys.put(hyperZonePlayer, sourceHash) == sourceHash) return

        try {
            val cached = findSourceCacheSafely(sourceHash)
            if (cached != null) {
                runtimeCache.markResolved(hyperZonePlayer, cached.textures)
                rememberPendingSkin(hyperZonePlayer, cached.skinId, "netease raw source cache hit")
                scheduleRawSkinBroadcast(hyperZonePlayer)
                return
            }

            val restored = restorer.restoreUploaded(pngBytes, normalized)
            ProfileSkinDebug.log { "[ProfileSkinFlow] raw NetEase skin MineSkin restore success: player=${hyperZonePlayer.logLabel}" }
            runtimeCache.markResolved(hyperZonePlayer, restored)
            val persisted = persistEligibleCacheEntry(source, restored, sourceHash)
            if (persisted != null) {
                rememberPendingSkin(hyperZonePlayer, persisted.skinId, "netease raw restored")
                logSaveResult(persisted, source, sourceHash, "netease raw restored")
            } else {
                warn {
                    "[ProfileSkinFlow] netease raw cache persistence failed; textures stay in memory only: player=${hyperZonePlayer.logLabel}"
                }
            }
            scheduleRawSkinBroadcast(hyperZonePlayer)
        } catch (throwable: Throwable) {
            processedRawSkinKeys.remove(hyperZonePlayer, sourceHash)
            ProfileSkinReadinessRegistry.markFailed(hyperZonePlayer.loginIdentity.uuid)
            throw throwable
        }
    }

    /**
     * 原始网易皮肤在登录/CONFIGURATION 阶段到达时，目标玩家可能尚未进入 PLAY。
     * 记录为待广播并立即尝试一次；随后按延迟重试，直到代理档案写入成功（玩家已进入 PLAY
     * 或后续收到 GameAreaEnter/FinishConfiguration 事件），避免 UpsertPlayerInfo 在 CONFIGURATION
     * 阶段被客户端忽略后不再刷新。
     */
    private fun scheduleRawSkinBroadcast(hyperZonePlayer: HyperZonePlayer) {
        pendingRawSkinBroadcasts.add(hyperZonePlayer)
        tryBroadcastRawSkin(hyperZonePlayer)
        if (pendingRawSkinBroadcasts.contains(hyperZonePlayer)) {
            scheduleBroadcastRetries(hyperZonePlayer, raw = true)
        }
    }

    /**
     * 晚到 Floodgate 皮肤：与网易原始皮肤相同，需要跨越 CONFIGURATION → PLAY 窗口重试。
     */
    private fun scheduleLateSkinBroadcast(hyperZonePlayer: HyperZonePlayer) {
        pendingLateSkinBroadcasts.add(hyperZonePlayer)
        tryBroadcastLateSkin(hyperZonePlayer)
        if (pendingLateSkinBroadcasts.contains(hyperZonePlayer)) {
            scheduleBroadcastRetries(hyperZonePlayer, raw = false)
        }
    }

    private fun scheduleBroadcastRetries(hyperZonePlayer: HyperZonePlayer, raw: Boolean) {
        BROADCAST_RETRY_DELAYS_MILLIS.forEach { delayMillis ->
            CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS).execute {
                runCatching {
                    if (raw) {
                        tryBroadcastRawSkin(hyperZonePlayer)
                    } else {
                        tryBroadcastLateSkin(hyperZonePlayer)
                    }
                }.onFailure { throwable ->
                    warn {
                        "[ProfileSkinFlow] delayed skin broadcast failed: player=${hyperZonePlayer.logLabel}, raw=$raw, reason=${throwable.message}"
                    }
                }
            }
        }
    }

    private fun tryBroadcastRawSkin(hyperZonePlayer: HyperZonePlayer): Boolean {
        if (!pendingRawSkinBroadcasts.contains(hyperZonePlayer)) {
            return true
        }
        if (tryBroadcastLateSkinInternal(hyperZonePlayer)) {
            // 代理档案已写入（放行流程可继续），即使目标尚未连上后端也标记就绪。
            ProfileSkinReadinessRegistry.markCompleted(hyperZonePlayer.loginIdentity.uuid)
            if (updateBroadcaster?.isDeliveryComplete(hyperZonePlayer) != false) {
                pendingRawSkinBroadcasts.remove(hyperZonePlayer)
                replaySelfIfInPlay(hyperZonePlayer)
                return true
            }
        }
        return false
    }

    private fun tryBroadcastLateSkin(hyperZonePlayer: HyperZonePlayer): Boolean {
        if (!pendingLateSkinBroadcasts.contains(hyperZonePlayer)) {
            return true
        }
        if (tryBroadcastLateSkinInternal(hyperZonePlayer)) {
            if (updateBroadcaster?.isDeliveryComplete(hyperZonePlayer) != false) {
                pendingLateSkinBroadcasts.remove(hyperZonePlayer)
                replaySelfIfInPlay(hyperZonePlayer)
                return true
            }
        }
        return false
    }

    private fun tryBroadcastLateSkinInternal(hyperZonePlayer: HyperZonePlayer): Boolean {
        if (!hyperZonePlayer.hasAttachedUser()) {
            return false
        }
        val proxyPlayer = hyperZonePlayer.getProxyPlayerOrNull() ?: return false
        if (!proxyPlayer.isActive) {
            return false
        }
        return broadcastLateSkinUpdate(hyperZonePlayer)
    }

    private fun replaySelfIfInPlay(hyperZonePlayer: HyperZonePlayer) {
        val proxyPlayer = hyperZonePlayer.getProxyPlayerOrNull() ?: return
        if (!proxyPlayer.isActive || !proxyPlayer.currentServer.isPresent) {
            return
        }
        runCatching { selfReplayService?.replaySelf(hyperZonePlayer) }.onFailure { throwable ->
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] late self replay failed: player=${hyperZonePlayer.logLabel}, reason=${throwable.message}"
            }
        }
    }

    /** 供事件回调与测试触发：重试尚未成功的原始/晚到皮肤广播。 */
    internal fun retryPendingSkinBroadcasts(hyperZonePlayer: HyperZonePlayer) {
        tryBroadcastRawSkin(hyperZonePlayer)
        tryBroadcastLateSkin(hyperZonePlayer)
    }

    @Subscribe
    fun onPlayerFinishConfiguration(event: PlayerFinishConfigurationEvent) {
        val hyperZonePlayer = runCatching { playerAccessor.getByPlayerOrNull(event.player()) }.getOrNull() ?: return
        retryPendingSkinBroadcasts(hyperZonePlayer)
    }

    @Subscribe
    fun onGameAreaEnter(event: GameAreaEnterEvent) {
        retryPendingSkinBroadcasts(event.hyperZonePlayer)
    }

    fun close() {
        rawSkinExecutor.shutdownNow()
        processedRawSkinKeys.clear()
        pendingRawSkinBroadcasts.clear()
        pendingLateSkinBroadcasts.clear()
    }

    private fun isFloodgateEntry(entryId: String): Boolean {
        return entryId.equals("floodgate", ignoreCase = true)
    }

    private fun broadcastLateSkinUpdate(hyperZonePlayer: HyperZonePlayer): Boolean {
        return runCatching {
            updateBroadcaster?.broadcastSkinUpdate(hyperZonePlayer) ?: false
        }.onFailure { throwable ->
            warn {
                "[ProfileSkinFlow] late skin broadcast failed: player=${hyperZonePlayer.logLabel}, reason=${throwable.message}"
            }
        }.getOrDefault(false)
    }

    @Subscribe
    fun onUserAttached(event: UserAttachedEvent) {
        val player = event.hyperZonePlayer
        retryPendingSkinBroadcasts(player)
        val skinId = pendingSkinBindings.remove(player)
        if (skinId != null) {
            if (bindingService.bind(event.profile.id, skinId)) {
                ProfileSkinDebug.log {
                    "[ProfileSkinFlow] skin_profile linked: profile=${event.profile.id}, skin=$skinId, player=${player.logLabel}"
                }
                return
            }

            pendingSkinBindings[player] = skinId
            warn {
                "[ProfileSkinFlow] skin_profile link failed: profile=${event.profile.id}, skin=$skinId, player=${player.logLabel}"
            }
            return
        }

        if (runtimeCache.hasEntry(player)) {
            // 本次预处理已给出结论（成功/回退/不可注入），直接使用内存结果，不再回查旧绑定。
            return
        }

        // 本次登录没有预处理结果（如离线/Floodgate 玩家），异步预取已落库的皮肤纹理。
        runtimeCache.preload(player, event.profile.id)
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        ProfileSkinReadinessRegistry.clear(event.player.uniqueId)
        runCatching {
            playerAccessor.getByPlayer(event.player)
        }.getOrNull()?.let { hyperZonePlayer ->
            pendingSkinBindings.remove(hyperZonePlayer)
            playersWithSkinProcessingPrompt.remove(hyperZonePlayer)
            processedRawSkinKeys.remove(hyperZonePlayer)
            pendingRawSkinBroadcasts.remove(hyperZonePlayer)
            pendingLateSkinBroadcasts.remove(hyperZonePlayer)
            ProfileSkinReadinessRegistry.clear(hyperZonePlayer.loginIdentity.uuid)
            ProfileSkinReadinessRegistry.clear(hyperZonePlayer.loginSuccessIdentity.uuid)
            runtimeCache.remove(hyperZonePlayer)
        }
    }

    /**
     * 将内存中已准备好的皮肤纹理注入 profile properties。
     *
     * 该回调在事件循环上同步执行，**禁止**在此处查询数据库：纹理来自 [ProfileSkinRuntimeCache]，
     * 由预处理阶段写入或 attach 阶段异步预取；缓存未命中时静默降级，不阻塞事件循环。
     */
    @Subscribe
    fun onApply(event: ProfilePropertiesApplyEvent) {
        val attachedUser = userService.getAttachedUser(event.hyperZonePlayer) ?: run {
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] apply listener failed: no attached DB profile, player=${event.hyperZonePlayer.logLabel}, base=${
                    describeProfile(event.baseProfile)
                }"
            }
            event.hyperZonePlayer.sendMessage(ProfileSkinMessages.repairFailed(event.hyperZonePlayer))
            return
        }

        val cachedTextures = runtimeCache.get(event.hyperZonePlayer) ?: run {
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] apply skipped: no in-memory skin textures yet: player=${event.hyperZonePlayer.logLabel}, profile=${attachedUser.id}, base=${
                    describeProfile(event.baseProfile)
                }"
            }
            return
        }

        val textureProperty = cachedTextures.toPropertyOrNull() ?: run {
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] apply skipped incomplete textures: player=${event.hyperZonePlayer.logLabel}, profile=${attachedUser.id}, valueLength=${cachedTextures.value.length}, signed=${cachedTextures.isSigned}"
            }
            return
        }

        event.properties.removeAll { it.name.equals("textures", ignoreCase = true) }
        event.properties.add(textureProperty)
    }

    /**
     * 查询同来源可复用缓存；数据库异常时仅告警并返回 null，让流程继续尝试 MineSkin 修复。
     */
    private fun findSourceCacheSafely(sourceHash: String): ProfileSkinCacheRecord? {
        return try {
            cacheRepository.findBySourceHash(sourceHash)
        } catch (e: Exception) {
            warn { "[ProfileSkinFlow] read source cache failed: sourceHash=${shortHash(sourceHash)}, reason=${e.message}" }
            null
        }
    }

    /**
     * 按显式分支持久化一条可复用的正式缓存行：
     * 1. 先拒绝未签名纹理；
     * 2. 有 sourceHash 时查询既有行；命中且内容未变化则跳过，否则调用 `update`；
     * 3. 未命中时构造新记录并调用 `create`。
     *
     * 任何数据库失败都会记录告警并返回 null；调用方不得在返回 null 时绑定 skinId。
     */
    private fun persistEligibleCacheEntry(
        source: ProfileSkinSource?,
        textures: ProfileSkinTextures,
        sourceHash: String?
    ): ProfileSkinCacheRecord? {
        if (!isFormalCacheEligible(textures)) {
            warn {
                "[ProfileSkinFlow] refusing to persist unsigned textures into skin_cache: source=${describeSource(source)}"
            }
            return null
        }

        val cacheEligible = !sourceHash.isNullOrBlank()
        return try {
            val existing = if (shouldUseSharedCacheEntry(sourceHash, cacheEligible)) {
                cacheRepository.findLatestBySourceHash(sourceHash!!)
            } else {
                null
            }
            if (shouldSkipSave(existing, source, textures, sourceHash, cacheEligible)) {
                return existing
            }

            val now = System.currentTimeMillis()
            if (existing == null) {
                val record = ProfileSkinCacheRecord(
                    skinId = UUID.randomUUID(),
                    sourceHash = sourceHash,
                    sourceCacheEligible = cacheEligible,
                    skinUrl = source?.skinUrl,
                    skinModel = source?.model,
                    textures = textures,
                    updatedAt = now
                )
                cacheRepository.create(record)
            } else {
                val updated = existing.copy(
                    sourceHash = sourceHash,
                    sourceCacheEligible = cacheEligible,
                    skinUrl = source?.skinUrl,
                    skinModel = source?.model,
                    textures = textures,
                    updatedAt = now
                )
                cacheRepository.update(updated)
            }
        } catch (e: Exception) {
            warn {
                "[ProfileSkinFlow] persist skin_cache failed; skinId not bound: source=${describeSource(source)}, sourceHash=${
                    shortHash(sourceHash)
                }, reason=${e.message}"
            }
            null
        }
    }

    private fun extractTextures(profile: GameProfile?): ProfileSkinTextures? {
        val property = profile?.properties?.firstOrNull { it.name.equals("textures", ignoreCase = true) } ?: return null
        return ProfileSkinTextures(property.value, property.signature)
    }

    private fun extractSkinSource(textures: ProfileSkinTextures?): ProfileSkinSource? {
        val value = textures?.value ?: return null
        val decoded = String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8)
        val root = JsonParser.parseString(decoded).asJsonObject
        val skin = root.getAsJsonObject("textures")
            ?.getAsJsonObject("SKIN")
            ?: return null
        val url = skin.getAsJsonPrimitive("url")?.asString ?: return null
        val model = skin.getAsJsonObject("metadata")
            ?.getAsJsonPrimitive("model")
            ?.asString
        return ProfileSkinSource(url, ProfileSkinModel.normalize(model))
    }

    private fun sourceHash(source: ProfileSkinSource): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val value = "${source.skinUrl}|${source.model}".toByteArray(StandardCharsets.UTF_8)
        return digest.digest(value).joinToString("") { "%02x".format(it) }
    }

    private fun describeProfile(profile: GameProfile?): String {
        if (profile == null) {
            return "null"
        }
        return "id=${profile.id}, name=${profile.name}, properties=${profile.properties.size}, textures=${
            describeTextures(
                extractTextures(profile)
            )
        }"
    }

    private fun describeTextures(textures: ProfileSkinTextures?): String {
        if (textures == null) {
            return "none"
        }
        return "present(valueLength=${textures.value.length}, signed=${textures.isSigned})"
    }

    private fun describeSource(source: ProfileSkinSource?): String {
        if (source == null) {
            return "none"
        }
        return "url=${source.skinUrl}, model=${source.model}"
    }

    private fun shortHash(value: String?): String {
        if (value.isNullOrBlank()) {
            return "none"
        }
        return value.take(12)
    }

    private fun isTrustedSignedEntry(entryId: String): Boolean {
        // Floodgate/Geyser 上传的 Bedrock 皮肤由上游签名，默认按受信任上游处理（不走 MineSkin 修复）。
        if (isFloodgateEntry(entryId)) {
            return true
        }
        return config.trustedSignedTextureEntries.any { it.equals(entryId, ignoreCase = true) }
    }

    private fun describeRestoreSkipReason(
        source: ProfileSkinSource?,
        shouldForceRestoreSignedTextures: Boolean
    ): String {
        if (source == null) {
            return if (shouldForceRestoreSignedTextures) {
                "missing source for untrusted signed textures"
            } else {
                "missing source"
            }
        }
        return if (shouldForceRestoreSignedTextures) {
            "untrusted signed textures without restore path"
        } else {
            "restoreUnsignedTextures disabled"
        }
    }

    private fun rememberPendingSkin(
        hyperZonePlayer: HyperZonePlayer,
        skinId: UUID,
        reason: String
    ) {
        pendingSkinBindings[hyperZonePlayer] = skinId
        val userUUID = userService.getAttachedUser(hyperZonePlayer)?.id ?: return
        if (bindingService.bind(userUUID, skinId)) {
            pendingSkinBindings.remove(hyperZonePlayer, skinId)
            ProfileSkinDebug.log {
                "[ProfileSkinFlow] immediate skin_profile link: profile=$userUUID, skin=$skinId, player=${hyperZonePlayer.logLabel}, reason=$reason"
            }
        } else {
            warn {
                "[ProfileSkinFlow] immediate skin_profile link failed: profile=$userUUID, skin=$skinId, player=${hyperZonePlayer.logLabel}, reason=$reason"
            }
        }
    }

    private fun logSaveResult(
        record: ProfileSkinCacheRecord,
        source: ProfileSkinSource?,
        sourceHash: String?,
        reason: String
    ) {
        ProfileSkinDebug.log {
            "[ProfileSkinFlow] skin cache written: skin=${record.skinId}, reason=$reason, sourceHash=${
                shortHash(sourceHash)
            }, reusable=${record.sourceCacheEligible}, source=${describeSource(source)}"
        }
    }

    private fun notifyProcessingStarted(player: HyperZonePlayer) {
        if (playersWithSkinProcessingPrompt.add(player)) {
            player.sendMessage(ProfileSkinMessages.processing(player))
        }
    }

    private fun notifyProcessingReady(player: HyperZonePlayer) {
        playersWithSkinProcessingPrompt.remove(player)
        player.sendMessage(ProfileSkinMessages.ready(player))
    }

    private fun notifyProcessingReadyWithFallback(player: HyperZonePlayer) {
        playersWithSkinProcessingPrompt.remove(player)
        player.sendMessage(ProfileSkinMessages.readyWithFallback(player))
    }

    private fun notifyNoSkin(player: HyperZonePlayer) {
        playersWithSkinProcessingPrompt.remove(player)
        player.sendMessage(ProfileSkinMessages.noSkin(player))
    }

    private companion object {
        /** 晚到皮肤广播重试时间点（毫秒）：覆盖 CONFIGURATION → 连接目标服 → PLAY 的窗口。 */
        private val BROADCAST_RETRY_DELAYS_MILLIS: LongArray = longArrayOf(500L, 1_500L, 3_000L, 5_000L)
    }
}
