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

package icu.h2l.login.auth.online.service

import icu.h2l.api.db.InGameProfileCandidate
import icu.h2l.api.log.warn
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.online.api.YggdrasilExternalEntryRegistry
import icu.h2l.login.auth.online.config.YggdrasilConfigLoader
import icu.h2l.login.auth.online.config.YggdrasilDebug
import icu.h2l.login.auth.online.credential.YggdrasilHyperZoneCredential
import icu.h2l.login.auth.online.db.EntryBindingStore
import icu.h2l.login.auth.online.manager.EntryConfigManager
import icu.h2l.login.auth.online.record.YggdrasilAuthResult
import icu.h2l.login.auth.online.record.YggdrasilCredentialCommit
import icu.h2l.login.auth.online.record.YggdrasilCredentialPreparation
import icu.h2l.login.auth.online.record.YggdrasilFailureReason
import java.util.*

/**
 * Yggdrasil 凭证准备与提交服务。
 *
 * 职责拆分：
 * - [prepareCredentialForSuccessfulAuth]：只读查询现有绑定、联动组与建档可行性，不写库；
 * - [commitPreparedAuth]：在真正向核心提交凭证时显式执行 create / update，并在失败时返回结构化原因；
 * - [findBoundProfileIdByAuthenticatedEntry]：只读查询当前认证结果对应的已绑定 User。
 */
class YggdrasilCredentialService(
    private val entryConfigManager: EntryConfigManager,
    private val userService: HyperZoneUserService,
    private val entryDatabaseHelper: EntryBindingStore
) {
    /**
     * 认证成功后的只读准备阶段。
     *
     * 不创建 User、不写入 Entry 表、不更新任何记录；仅解析已绑定 User、
     * 联动组命中情况与当前注册名是否可以建档。
     */
    fun prepareCredentialForSuccessfulAuth(
        handler: HyperZonePlayer,
        result: YggdrasilAuthResult.Success,
        registrationNameOverride: String? = null,
    ): YggdrasilCredentialPreparation {
        if (userService.getAttachedUser(handler) != null) {
            return YggdrasilCredentialPreparation(credentialToSubmit = null)
        }

        val authenticatedName = result.profile.name
        val authenticatedUuid = result.profile.id
        val registrationName = resolveRegistrationName(registrationNameOverride, authenticatedName)
        val suggestedUuid = resolveProfileResolveUuid(result)

        val directRows = entryDatabaseHelper.findEntriesByUuid(result.entryId, authenticatedUuid)
        val distinctDirectPids = directRows.map { it.userUUID }.distinct()
        if (distinctDirectPids.size > 1) {
            val detail = "entry=${result.entryId} uuid=$authenticatedUuid pids=$distinctDirectPids"
            warn { "Yggdrasil Entry 绑定冲突: $detail" }
            return YggdrasilCredentialPreparation(
                failureReason = YggdrasilFailureReason.EntryBindConflict(detail)
            )
        }
        val directUserUUID = distinctDirectPids.singleOrNull()
        if (directUserUUID != null) {
            if (userService.getUser(directUserUUID) == null) {
                warn { "Yggdrasil Entry ${result.entryId} 绑定的 User $directUserUUID 不存在" }
                return YggdrasilCredentialPreparation(
                    failureReason = YggdrasilFailureReason.BoundUserMissing
                )
            }
            return YggdrasilCredentialPreparation(
                credentialToSubmit = yggdrasilCredential(
                    entryId = result.entryId,
                    authenticatedName = authenticatedName,
                    authenticatedUuid = authenticatedUuid,
                    suggestedProfileCreateUuid = suggestedUuid,
                    knownUserUUID = directUserUUID,
                    registrationName = registrationName,
                ),
                registrationName = registrationName,
                boundUserUUID = directUserUUID,
            )
        }

        val linkedUserUUID = findLinkedProfileId(result)
        if (linkedUserUUID != null && validateLinkedBinding(result, linkedUserUUID)) {
            if (userService.getUser(linkedUserUUID) == null) {
                warn { "Yggdrasil 联动入口 ${result.entryId} 指向的 User $linkedUserUUID 不存在" }
                return YggdrasilCredentialPreparation(
                    failureReason = YggdrasilFailureReason.BoundUserMissing
                )
            }
            return YggdrasilCredentialPreparation(
                credentialToSubmit = yggdrasilCredential(
                    entryId = result.entryId,
                    authenticatedName = authenticatedName,
                    authenticatedUuid = authenticatedUuid,
                    suggestedProfileCreateUuid = suggestedUuid,
                    knownUserUUID = linkedUserUUID,
                    registrationName = registrationName,
                ),
                registrationName = registrationName,
                boundUserUUID = linkedUserUUID,
                linkGroupBinding = true,
            )
        }

        val probeCredential = yggdrasilCredential(
            entryId = result.entryId,
            authenticatedName = authenticatedName,
            authenticatedUuid = authenticatedUuid,
            suggestedProfileCreateUuid = suggestedUuid,
            registrationName = registrationName,
        )
        val createAllowed = userService.canCreateUser(probeCredential)
        return YggdrasilCredentialPreparation(
            credentialToSubmit = probeCredential,
            registrationName = registrationName,
            createAllowed = createAllowed,
        )
    }

    /**
     * 在真正提交凭证给核心时执行显式写入。
     *
     * 分支顺序：
     * 1. 已存在直接绑定：只读校验后，名称变化时显式 updateEntryName；
     * 2. 联动组绑定：显式 createEntry（若并发产生同 pid 行则显式 updateEntryName）；
     * 3. 无绑定：若允许建档则 createUser + createEntry；不允许建档则返回未绑定凭证（留给 /rename 或 /bindcode use）。
     */
    fun commitPreparedAuth(
        handler: HyperZonePlayer,
        result: YggdrasilAuthResult.Success,
        preparation: YggdrasilCredentialPreparation,
    ): YggdrasilCredentialCommit {
        if (userService.getAttachedUser(handler) != null) {
            return YggdrasilCredentialCommit(credentialToSubmit = null)
        }
        preparation.failureReason?.let { failureReason ->
            return YggdrasilCredentialCommit(failureReason = failureReason)
        }

        val authenticatedName = result.profile.name
        val authenticatedUuid = result.profile.id
        val registrationName = preparation.registrationName
            ?: resolveRegistrationName(null, authenticatedName)
        val suggestedUuid = resolveProfileResolveUuid(result)

        val directRows = entryDatabaseHelper.findEntriesByUuid(result.entryId, authenticatedUuid)
        val distinctDirectPids = directRows.map { it.userUUID }.distinct()
        if (distinctDirectPids.size > 1) {
            val detail = "entry=${result.entryId} uuid=$authenticatedUuid pids=$distinctDirectPids"
            warn { "Yggdrasil Entry 绑定冲突: $detail" }
            return YggdrasilCredentialCommit(
                failureReason = YggdrasilFailureReason.EntryBindConflict(detail)
            )
        }
        val directUserUUID = distinctDirectPids.singleOrNull()
        if (directUserUUID != null) {
            if (userService.getUser(directUserUUID) == null) {
                return YggdrasilCredentialCommit(
                    failureReason = YggdrasilFailureReason.BoundUserMissing
                )
            }
            if (directRows.any { it.name != authenticatedName }) {
                entryDatabaseHelper.updateEntryName(result.entryId, authenticatedUuid, authenticatedName)
            }
            YggdrasilUnbindGuard.clear(result.entryId, authenticatedUuid)
            return YggdrasilCredentialCommit(
                credentialToSubmit = yggdrasilCredential(
                    entryId = result.entryId,
                    authenticatedName = authenticatedName,
                    authenticatedUuid = authenticatedUuid,
                    suggestedProfileCreateUuid = suggestedUuid,
                    knownUserUUID = directUserUUID,
                    registrationName = registrationName,
                )
            )
        }

        val linkedUserUUID = preparation.boundUserUUID
            ?.takeIf { preparation.linkGroupBinding }
            ?: findLinkedProfileId(result)?.takeIf { validateLinkedBinding(result, it) }
        if (linkedUserUUID != null) {
            if (userService.getUser(linkedUserUUID) == null) {
                return YggdrasilCredentialCommit(
                    failureReason = YggdrasilFailureReason.BoundUserMissing
                )
            }
            val created = entryDatabaseHelper.createEntry(
                entryId = result.entryId,
                name = authenticatedName,
                uuid = authenticatedUuid,
                pid = linkedUserUUID,
            )
            if (!created) {
                val rows = entryDatabaseHelper.findEntriesByUuid(result.entryId, authenticatedUuid)
                val pids = rows.map { it.userUUID }.distinct()
                if (pids != listOf(linkedUserUUID)) {
                    val detail = "entry=${result.entryId} uuid=$authenticatedUuid linkedPid=$linkedUserUUID existing=$pids"
                    warn { "Yggdrasil 联动入口绑定失败: $detail" }
                    return YggdrasilCredentialCommit(
                        failureReason = YggdrasilFailureReason.EntryBindConflict(detail)
                    )
                }
                if (rows.any { it.name != authenticatedName }) {
                    entryDatabaseHelper.updateEntryName(result.entryId, authenticatedUuid, authenticatedName)
                }
            }
            YggdrasilUnbindGuard.clear(result.entryId, authenticatedUuid)
            return YggdrasilCredentialCommit(
                credentialToSubmit = yggdrasilCredential(
                    entryId = result.entryId,
                    authenticatedName = authenticatedName,
                    authenticatedUuid = authenticatedUuid,
                    suggestedProfileCreateUuid = suggestedUuid,
                    knownUserUUID = linkedUserUUID,
                    registrationName = registrationName,
                )
            )
        }

        val probeCredential = yggdrasilCredential(
            entryId = result.entryId,
            authenticatedName = authenticatedName,
            authenticatedUuid = authenticatedUuid,
            suggestedProfileCreateUuid = suggestedUuid,
            registrationName = registrationName,
        )
        if (!userService.canCreateUser(probeCredential)) {
            return YggdrasilCredentialCommit(credentialToSubmit = probeCredential)
        }

        val createdUser = try {
            userService.createUser(probeCredential)
        } catch (throwable: IllegalStateException) {
            if (!userService.canCreateUser(probeCredential)) {
                return YggdrasilCredentialCommit(credentialToSubmit = probeCredential)
            }
            return YggdrasilCredentialCommit(
                failureReason = YggdrasilFailureReason.UserCreateFailed(throwable.message)
            )
        } catch (throwable: Throwable) {
            return YggdrasilCredentialCommit(
                failureReason = YggdrasilFailureReason.UserCreateFailed(throwable.message)
            )
        }

        val bound = entryDatabaseHelper.createEntry(
            entryId = result.entryId,
            name = authenticatedName,
            uuid = authenticatedUuid,
            pid = createdUser.id,
        )
        if (bound) {
            YggdrasilUnbindGuard.clear(result.entryId, authenticatedUuid)
        }
        if (!bound) {
            // Entry 写入失败时不能通过现有 API 删除已创建 User；记录明确错误并由上层按失败处理。
            // 正常情况下 createEntry 仅在并发冲突/数据库异常时失败，prepare 阶段已排除已有绑定。
            val rows = entryDatabaseHelper.findEntriesByUuid(result.entryId, authenticatedUuid)
            val pids = rows.map { it.userUUID }.distinct()
            if (pids == listOf(createdUser.id)) {
                if (rows.any { it.name != authenticatedName }) {
                    entryDatabaseHelper.updateEntryName(result.entryId, authenticatedUuid, authenticatedName)
                }
            } else {
                val detail = "entry=${result.entryId} uuid=$authenticatedUuid createdUser=${createdUser.id} existing=$pids"
                warn { "Yggdrasil 玩家 $authenticatedName 已创建 User ${createdUser.id}，但 Entry 绑定写入失败: $detail" }
                return YggdrasilCredentialCommit(
                    failureReason = YggdrasilFailureReason.EntryBindFailed(detail)
                )
            }
        }
        return YggdrasilCredentialCommit(
            credentialToSubmit = yggdrasilCredential(
                entryId = result.entryId,
                authenticatedName = authenticatedName,
                authenticatedUuid = authenticatedUuid,
                suggestedProfileCreateUuid = suggestedUuid,
                knownUserUUID = createdUser.id,
                registrationName = registrationName,
            )
        )
    }

    /**
     * 只读查询当前认证结果对应的已绑定 User UUID。
     *
     * 先查当前入口的直接绑定；未命中时再按联动组查询其他入口的同 UUID 绑定并做只读校验。
     * 本方法不写库、不自动绑定、不更新名称；显式绑定发生在 [commitPreparedAuth]。
     */
    fun findBoundProfileIdByAuthenticatedEntry(success: YggdrasilAuthResult.Success): UUID? {
        val directRows = entryDatabaseHelper.findEntriesByUuid(success.entryId, success.profile.id)
        val distinctDirectPids = directRows.map { it.userUUID }.distinct()
        if (distinctDirectPids.size > 1) {
            warn {
                "Yggdrasil Entry ${success.entryId} 中 UUID=${success.profile.id} 存在多个绑定: $distinctDirectPids"
            }
            return null
        }
        distinctDirectPids.singleOrNull()?.let { return it }

        val linkedUserUUID = findLinkedProfileId(success) ?: return null
        if (!validateLinkedBinding(success, linkedUserUUID)) {
            return null
        }
        return linkedUserUUID
    }

    /**
     * 在配置的联动组内查找同 UUID 的其他入口绑定（只读）。
     *
     * 只有组内所有命中记录都指向同一个 User 时才自动联动；
     * 指向多个 User 时拒绝自动绑定，交由玩家走手动绑定流程。
     */
    private fun findLinkedProfileId(success: YggdrasilAuthResult.Success): UUID? {
        if (YggdrasilUnbindGuard.isSuppressed(success.entryId, success.profile.id)) {
            return null
        }
        val currentEntry = success.entryId.lowercase()
        val groups = YggdrasilConfigLoader.getConfig().linkGroups.values
        val group = groups.firstOrNull { entries ->
            entries.any { it.equals(currentEntry, ignoreCase = true) }
        } ?: return null

        val linkedEntries = group.asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it != currentEntry }
            .distinct()
            .toList()
        if (linkedEntries.isEmpty()) {
            return null
        }

        val userUUIDs = entryDatabaseHelper.findProfileIdsByUuid(linkedEntries, success.profile.id)
        if (userUUIDs.size > 1) {
            warn {
                "Yggdrasil 联动组内 UUID ${success.profile.id} 同时绑定多个 User: $userUUIDs，跳过自动绑定"
            }
            return null
        }
        return userUUIDs.singleOrNull()
    }

    /**
     * 只读校验联动绑定候选是否与目标 User 的现有 InGameProfile 冲突。
     */
    private fun validateLinkedBinding(success: YggdrasilAuthResult.Success, linkedUserUUID: UUID): Boolean {
        val entryConfig = entryConfigManager.getConfigById(success.entryId)
        val resolvedUuid = if (entryConfig?.yggdrasil?.passYggdrasilUuidToProfileResolve == true) {
            success.profile.id
        } else {
            userService.defaultGameUuid(success.profile.name)
        }
        val candidate = InGameProfileCandidate(
            channel = "yggdrasil",
            name = success.profile.name,
            uuid = resolvedUuid,
            channelEntry = success.entryId,
            channelAccountId = success.profile.id.toString(),
        )
        val existingIdentity = userService.findInGameProfileByUuid(resolvedUuid)
        if (existingIdentity == null || existingIdentity.userUUID != linkedUserUUID) {
            userService.validateInGameProfileCandidate(linkedUserUUID, candidate)?.let { reason ->
                warn {
                    "Yggdrasil 联动入口 ${success.entryId} 自动绑定到 User $linkedUserUUID 被拒绝: $reason"
                }
                return false
            }
        }
        return true
    }

    private fun resolveRegistrationName(override: String?, authenticatedName: String): String {
        return override?.trim()?.takeIf { it.isNotEmpty() } ?: authenticatedName
    }

    private fun resolveProfileResolveUuid(result: YggdrasilAuthResult.Success): UUID? {
        val entryConfig = entryConfigManager.getConfigById(result.entryId)
        if (entryConfig == null) {
            YggdrasilDebug.log {
                "[YggdrasilFlow] 未找到 Entry ${result.entryId} 的配置，User 解析回退为透传远端 UUID: ${result.profile.id}"
            }
            return result.profile.id
        }

        return if (entryConfig.yggdrasil.passYggdrasilUuidToProfileResolve) {
            result.profile.id
        } else {
            null
        }
    }

    private fun yggdrasilCredential(
        entryId: String,
        authenticatedName: String,
        authenticatedUuid: UUID,
        suggestedProfileCreateUuid: UUID?,
        knownUserUUID: UUID? = null,
        registrationName: String = authenticatedName,
    ): YggdrasilHyperZoneCredential {
        val entryConfig = entryConfigManager.getConfigById(entryId)
        val entryName = entryConfig?.name?.trim()?.takeIf { it.isNotEmpty() } ?: entryId
        val external = YggdrasilExternalEntryRegistry.find(entryId)
        return YggdrasilHyperZoneCredential(
            entryDatabaseHelper = entryDatabaseHelper,
            entryId = entryId,
            authenticatedName = authenticatedName,
            authenticatedUUID = authenticatedUuid,
            suggestedProfileCreateUuid = suggestedProfileCreateUuid,
            knownUserUUID = knownUserUUID,
            registrationName = registrationName,
            entryName = entryName,
            official = isOfficialEntry(entryId, entryConfig),
            channelIdOverride = external?.channelId,
            loginMethodOverride = external?.loginMethod,
        )
    }

    private companion object {
        private val HOST_PATTERN = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://([^/:?#]+)")
    }

    /**
     * 判断 Yggdrasil 入口是否为官方正版入口：
     * - 入口 id 为 `mojang`（不区分大小写）；或
     * - 验证 URL 主机为 `sessionserver.mojang.com` / `*.mojang.com`。
     */
    private fun isOfficialEntry(entryId: String, entryConfig: icu.h2l.login.auth.online.config.EntryConfig?): Boolean {
        val id = entryConfig?.id?.trim()?.takeIf { it.isNotEmpty() } ?: entryId
        if (id.equals("mojang", ignoreCase = true)) {
            return true
        }
        val url = entryConfig?.yggdrasil?.url.orEmpty()
        val host = HOST_PATTERN.find(url)?.groupValues?.getOrNull(1) ?: return false
        return host.equals("sessionserver.mojang.com", ignoreCase = true) ||
            host.endsWith(".mojang.com", ignoreCase = true)
    }
}
