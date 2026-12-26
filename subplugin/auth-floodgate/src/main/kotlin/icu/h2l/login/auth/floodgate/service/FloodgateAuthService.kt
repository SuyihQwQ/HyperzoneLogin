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

package icu.h2l.login.auth.floodgate.service

import com.velocitypowered.api.proxy.Player
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.db.InGameProfileCandidate
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.api.profile.HyperZoneUserServiceProvider
import icu.h2l.login.auth.floodgate.FloodgateMessages
import icu.h2l.login.auth.floodgate.config.FloodgateAuthConfig
import icu.h2l.login.auth.floodgate.credential.FloodgateHyperZoneCredential
import icu.h2l.login.auth.floodgate.db.FloodgateAuthRepository
import icu.h2l.login.auth.floodgate.config.FloodgateDebug
import io.netty.channel.Channel
import net.kyori.adventure.text.Component
import java.util.*

class FloodgateAuthService(
    private val api: HyperZoneApi,
    private val floodgateApiHolder: FloodgateApiHolder,
    private val sessionHolder: FloodgateSessionHolder,
    private val repository: FloodgateAuthRepository,
    private val config: FloodgateAuthConfig = FloodgateAuthConfig(),
    private val userService: HyperZoneUserService = HyperZoneUserServiceProvider.get(),
    private val configProvider: () -> FloodgateAuthConfig = { config },
) {
    private val logger = java.util.logging.Logger.getLogger("hzl-auth-floodgate")

    private fun trace(message: String) {
        FloodgateDebug.log(message)
    }

    private fun currentConfig(): FloodgateAuthConfig = configProvider()

    sealed interface VerifyResult {
        data object NotFloodgate : VerifyResult
        data object Accepted : VerifyResult
        data class Failed(val userMessage: Component) : VerifyResult
    }

    data class CompleteResult(
        val handled: Boolean,
        val passed: Boolean,
        val credential: FloodgateHyperZoneCredential? = null,
        val userUUIDHint: UUID? = null,
        val disconnectOnFailure: Boolean = false,
        val userMessage: Component? = null
    )

    /**
     * Floodgate 会跳过 HZL 自订的 OpenPreLogin/OpenStartAuth 事件，
     * 因此这里负责：识别 Floodgate、创建登录期玩家对象、记录会话。
     *
     * 登录期玩家对象必须在此创建，否则后续 `LoginHandleRequestEvent`、
     * `UnAttachedPlayerListener` 与 `/rename`、`/bindcode` 都拿不到会话上下文。
     */
    fun acceptInitialProfile(channel: Channel, userName: String, userUUID: UUID, xuid: Long): VerifyResult {
        trace(
            "acceptInitialProfile start channel=$channel userName=$userName userUUID=$userUUID xuid=$xuid adapter=${api.serverAdapter?.javaClass?.name ?: "null"}"
        )
        if (!floodgateApiHolder.isFloodgatePlayer(userUUID)) {
            trace("acceptInitialProfile ignored: not floodgate channel=$channel userUUID=$userUUID")
            return VerifyResult.NotFloodgate
        }

        val normalizedUserName = normalizeUserName(userName)
        trace(
            "acceptInitialProfile floodgate detected channel=$channel rawName=$userName normalizedName=$normalizedUserName userUUID=$userUUID xuid=$xuid"
        )

        sessionHolder.remember(channel, normalizedUserName, userUUID, xuid)
        val loginPlayer = ensureLoginPlayer(channel, normalizedUserName, userUUID)
        if (loginPlayer == null) {
            sessionHolder.remove(channel)
            trace(
                "acceptInitialProfile failed to initialize login player channel=$channel normalizedName=$normalizedUserName userUUID=$userUUID"
            )
            return VerifyResult.Failed(FloodgateMessages.initPlayerFailed())
        }
        trace(
            "acceptInitialProfile session remembered channel=$channel normalizedName=$normalizedUserName userUUID=$userUUID xuid=$xuid loginPlayer=${loginPlayer.logLabel}"
        )

        return VerifyResult.Accepted
    }

    /**
     * 完成 Floodgate 可信认证：解析/显式创建档案、写入渠道绑定并返回凭证。
     *
     * 登录流程绝不静默合并两个已有 User；绑定冲突时返回明确提示，
     * 由玩家显式使用 `/bindcode` 或联系管理员处理。
     */
    fun complete(channel: Channel, player: Player, playerName: String): CompleteResult {
        val rawSession = sessionHolder.get(channel)
        trace(
            "complete start channel=$channel player=$playerName sessionPresent=${rawSession != null}"
        )
        if (rawSession == null) {
            trace("complete ignored channel=$channel player=$playerName: no floodgate session")
            return CompleteResult(handled = false, passed = false)
        }

        val cfg = currentConfig()
        val userName = rawSession.userName
        val userUUID = rawSession.userUUID
        val xuid = rawSession.xuid

        trace(
            "complete identity channel=$channel name=$userName userUUID=$userUUID xuid=$xuid"
        )

        val loginPlayer = ensureLoginPlayer(channel, userName, userUUID)
        if (loginPlayer == null) {
            trace("complete failed channel=$channel player=$playerName: login player unavailable")
            return CompleteResult(
                handled = true,
                passed = false,
                disconnectOnFailure = true,
                userMessage = FloodgateMessages.initPlayerFailed()
            )
        }

        val suggestedProfileCreateUuid = resolveProfileUuid(cfg, userUUID)
        // 允许等待区会话通过 /rename 覆盖待建档注册名；未改名时回退到 Floodgate 可信名称。
        val registrationName = loginPlayer.registrationName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: userName
        val effectiveLoginMethod = loginPlayer.loginMethod

        return try {
            val existingUserUUID = repository.findProfileIdByXuid(xuid)
            if (existingUserUUID != null) {
                FloodgateAutoBindGuard.clear(xuid)
            }
            val knownUserUUID: UUID? = if (existingUserUUID != null) {
                val conflictMessage = reconcileExistingBinding(
                    cfg = cfg,
                    source = player,
                    existingUserUUID = existingUserUUID,
                    xuid = xuid,
                    userName = registrationName,
                    userUUID = userUUID,
                )
                if (conflictMessage != null) {
                    trace("complete blocked channel=$channel player=$playerName: binding conflict")
                    return CompleteResult(
                        handled = true,
                        passed = false,
                        disconnectOnFailure = false,
                        userMessage = conflictMessage
                    )
                }
                existingUserUUID
            } else {
                tryAutoBindLinkedProfile(
                    cfg = cfg,
                    xuid = xuid,
                    userName = registrationName,
                    userUUID = userUUID,
                    suggestedProfileCreateUuid = suggestedProfileCreateUuid,
                ) ?: createAndBindProfileIfAllowed(
                    loginPlayer = loginPlayer,
                    xuid = xuid,
                    userName = registrationName,
                    userUUID = userUUID,
                    suggestedProfileCreateUuid = suggestedProfileCreateUuid,
                    loginMethodOverride = effectiveLoginMethod,
                )
            }

            if (knownUserUUID == null) {
                // 认证本身已通过，但当前名称/身份与已有档案冲突，无法自动建档。
                // 提交未绑定凭证并保留 Floodgate 会话，让玩家按提示使用 /rename 或 /bindcode use；
                // 不能直接返回失败，否则玩家没有可绑定/可改名的凭证（/rename、/bindcode 会报无凭证）。
                trace("complete pending-bind channel=$channel player=$playerName registrationName=$registrationName")
                val pendingCredential = FloodgateHyperZoneCredential(
                    repository = repository,
                    trustedName = registrationName,
                    trustedUuid = userUUID,
                    xuid = xuid,
                    suggestedProfileCreateUuid = suggestedProfileCreateUuid,
                    knownUserUUID = null,
                    loginMethodOverride = effectiveLoginMethod,
                )
                return CompleteResult(
                    handled = true,
                    passed = true,
                    credential = pendingCredential,
                    userUUIDHint = null,
                )
            }

            val credential = FloodgateHyperZoneCredential(
                repository = repository,
                trustedName = registrationName,
                trustedUuid = userUUID,
                xuid = xuid,
                suggestedProfileCreateUuid = suggestedProfileCreateUuid,
                knownUserUUID = knownUserUUID,
                loginMethodOverride = effectiveLoginMethod,
            )
            sessionHolder.remove(channel)
            trace("complete success channel=$channel player=$playerName sessionCleared=true")
            CompleteResult(
                handled = true,
                passed = true,
                credential = credential,
                userUUIDHint = knownUserUUID
            )
        } catch (throwable: Throwable) {
            logger.warning("Floodgate 玩家 $playerName 完成认证失败: ${throwable.message}")
            trace(
                "complete failed channel=$channel player=$playerName error=${throwable.message}"
            )
            CompleteResult(
                handled = true,
                passed = false,
                disconnectOnFailure = true,
                userMessage = FloodgateMessages.completeFailed(player)
            )
        }
    }

    /**
     * 处理已存在 XUID 绑定的登录。
     *
     * - 若开启 `autoBindLinkedUuid` 且当前渠道 UUID 属于另一个 User，则拒绝登录并提示冲突，
     *   绝不静默合并两个已有 User；
     * - 否则显式更新渠道名称与游戏 UUID（仅当变化时），返回 null 表示无冲突。
     */
    private fun reconcileExistingBinding(
        cfg: FloodgateAuthConfig,
        source: Player,
        existingUserUUID: UUID,
        xuid: Long,
        userName: String,
        userUUID: UUID,
    ): Component? {
        if (cfg.autoBindLinkedUuid) {
            val gameIdentity = userService.findInGameProfileByUuid(userUUID)
            if (gameIdentity != null && gameIdentity.userUUID != existingUserUUID) {
                trace(
                    "binding conflict xuid=$xuid existingUser=$existingUserUUID " +
                        "gameIdentityOwner=${gameIdentity.userUUID} gameUuid=$userUUID"
                )
                return FloodgateMessages.bindingConflict(source)
            }
        }

        val existing = repository.getByXuid(xuid)
        if (existing != null && existing.name != userName) {
            if (!repository.updateEntryName(xuid, userName)) {
                trace("update entry name failed xuid=$xuid")
            }
        }
        if (existing == null || existing.gameUuid != userUUID) {
            if (!repository.updateGameUuid(xuid, userUUID)) {
                trace("update game uuid failed xuid=$xuid")
            }
        }
        return null
    }

    /**
     * 仅按 `autoBindLinkedUuid` 配置，把尚未绑定的 XUID 显式绑定到拥有相同游戏 UUID 的既有档案。
     *
     * 该路径只创建新的渠道绑定行，不合并、不改写任何已有 User / InGameProfile / 渠道绑定。
     */
    private fun tryAutoBindLinkedProfile(
        cfg: FloodgateAuthConfig,
        xuid: Long,
        userName: String,
        userUUID: UUID,
        suggestedProfileCreateUuid: UUID?,
    ): UUID? {
        if (!cfg.autoBindLinkedUuid) {
            return null
        }
        if (FloodgateAutoBindGuard.isSuppressed(xuid)) {
            trace("auto-bind suppressed after explicit unbind xuid=$xuid")
            return null
        }

        val linkedProfile = userService.getUserByGameUuid(userUUID) ?: return null
        val candidate = InGameProfileCandidate(
            channel = "floodgate",
            name = userName,
            uuid = suggestedProfileCreateUuid,
            channelEntry = "",
            channelAccountId = xuid.toString(),
        )
        val resolvedUuid = candidate.uuid ?: userService.defaultGameUuid(candidate.name)
        val existingIdentity = userService.findInGameProfileByUuid(resolvedUuid)
        if (existingIdentity == null || existingIdentity.userUUID != linkedProfile.id) {
            userService.validateInGameProfileCandidate(linkedProfile.id, candidate)?.let { reason ->
                trace("auto-bind rejected xuid=$xuid linkedProfile=${linkedProfile.id} reason=$reason")
                return null
            }
        }
        if (!repository.create(userName, xuid, linkedProfile.id)) {
            return null
        }
        if (!repository.updateGameUuid(xuid, userUUID)) {
            trace("auto-bind update game uuid failed xuid=$xuid")
        }
        trace(
            "auto-bind linked Floodgate account channel=$userUUID xuid=$xuid linkedProfile=${linkedProfile.id}"
        )
        return linkedProfile.id
    }

    private fun createAndBindProfileIfAllowed(
        loginPlayer: HyperZonePlayer,
        xuid: Long,
        userName: String,
        userUUID: UUID,
        suggestedProfileCreateUuid: UUID?,
        loginMethodOverride: HyperZoneLoginMethod?,
    ): UUID? {
        // 使用凭证与 ProfileService 交互，避免裸露传递注册名与 UUID
        val candidateCredential = FloodgateHyperZoneCredential(
            repository = repository,
            trustedName = userName,
            trustedUuid = userUUID,
            xuid = xuid,
            suggestedProfileCreateUuid = suggestedProfileCreateUuid,
            loginMethodOverride = loginMethodOverride,
        )
        if (!userService.canCreateUser(candidateCredential)) {
            return null
        }

        val createdUser = userService.createUser(candidateCredential)
        loginPlayer.markRegistrationCreatedThisSession()
        if (!repository.create(userName, xuid, createdUser.id)) {
            throw IllegalStateException(
                "Floodgate 玩家 $userName($xuid) User 已创建，但模块绑定写入失败"
            )
        }
        FloodgateAutoBindGuard.clear(xuid)
        if (!repository.updateGameUuid(xuid, userUUID)) {
            trace("create profile update game uuid failed xuid=$xuid")
        }
        return createdUser.id
    }

    /**
     * 确保当前 channel 存在登录期 `HyperZonePlayer`。
     *
     * Floodgate 可能在 HZL 的 OpenPreLogin 之前完成登录，因此这里按需补建一次；
     * 已存在（或并发创建成功）时直接复用，绝不重复创建。
     */
    private fun ensureLoginPlayer(channel: Channel, userName: String, userUUID: UUID): HyperZonePlayer? {
        val accessor = api.hyperZonePlayers
        runCatching { accessor.getByChannel(channel) }.getOrNull()?.let { return it }
        return runCatching {
            accessor.create(channel, userName, userUUID, isOnline = true)
        }.getOrElse { throwable ->
            runCatching { accessor.getByChannel(channel) }.getOrNull() ?: run {
                trace("ensureLoginPlayer failed channel=$channel userName=$userName reason=${throwable.message}")
                null
            }
        }
    }

    fun clear(channel: Channel) {
        sessionHolder.remove(channel)
    }

    private fun normalizeUserName(userName: String): String {
        if (!currentConfig().stripUsernamePrefix) {
            return userName
        }

        val playerPrefix = floodgateApiHolder.getPlayerPrefix()
        if (playerPrefix.isBlank() || !userName.startsWith(playerPrefix)) {
            return userName
        }

        val stripped = userName.removePrefix(playerPrefix)
        return stripped.ifEmpty { userName }
    }

    private fun resolveProfileUuid(cfg: FloodgateAuthConfig, userUUID: UUID): UUID? {
        return if (cfg.passFloodgateUuidToProfileResolve) userUUID else null
    }
}
