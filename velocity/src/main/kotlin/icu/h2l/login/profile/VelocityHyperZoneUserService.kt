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

package icu.h2l.login.profile

import icu.h2l.api.db.InGameProfile
import icu.h2l.api.db.InGameProfileCandidate
import icu.h2l.api.db.User
import icu.h2l.api.event.profile.UserAttachedEvent
import icu.h2l.api.log.warn
import icu.h2l.api.player.BackendAttemptListOverrideRegistry
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.profile.HyperZoneCredential
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.api.profile.InGameProfileConflictException
import icu.h2l.api.profile.ProfileRegistrationMethodResolverRegistry
import icu.h2l.api.profile.UserMergeHandlerRegistry
import icu.h2l.api.util.RemapUtils
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.database.helper.BindingCodeStore
import icu.h2l.login.database.helper.InGameProfileDatabaseHelper
import icu.h2l.login.database.helper.UserDatabaseHelper
import icu.h2l.login.player.VelocityHyperZonePlayer
import icu.h2l.login.database.helper.UserRow
import icu.h2l.login.util.debugOutPreTrace
import java.util.*

/**
 * Velocity 侧账号/游戏内身份服务。
 *
 * 数据库层只提供两个明确职责的 helper：
 * - [UserDatabaseHelper]：只读写 profile 表；
 * - [InGameProfileDatabaseHelper]：只读写 in_game_profile 表。
 *
 * User 与 InGameProfile 的协调、冲突判断与活动身份解析集中在本服务中。
 */
class VelocityHyperZoneUserService(
    private val userDatabaseHelper: UserDatabaseHelper,
    private val inGameProfileDatabaseHelper: InGameProfileDatabaseHelper,
    private val bindingCodeStore: BindingCodeStore,
) : HyperZoneUserService {
    companion object {
        private const val PROFILE_INSERT_RETRIES = 3
    }

    override fun getUser(userUUID: UUID): User? {
        val row = userDatabaseHelper.getRow(userUUID) ?: return null
        val user = User(
            id = row.id,
            activeInGameProfileId = row.activeInGameProfileId,
            registrationLoginMethod = row.registrationLoginMethod,
            registrationLoginMethodKey = row.registrationLoginMethodKey,
        )
        if (row.registrationLoginMethod != null) {
            return user
        }
        // 旧版本档案没有注册方式记录：尝试从模块绑定表按当前活动身份推断并回填。
        val resolution = ProfileRegistrationMethodResolverRegistry.resolve(
            user,
            resolveActiveInGameProfile(row),
        ) ?: return user
        return runCatching {
            userDatabaseHelper.updateRegistrationLoginMethod(
                user.id,
                resolution.loginMethod,
                resolution.attemptListKey,
            )
            user.copy(
                registrationLoginMethod = resolution.loginMethod,
                registrationLoginMethodKey = resolution.attemptListKey,
            )
        }.getOrElse { user }
    }

    override fun getUserByName(name: String): User? {
        val matched = inGameProfileDatabaseHelper.listByNameLower(name.trim().lowercase(Locale.ROOT))
        val distinctUserUUIDs = matched.map { it.userUUID }.distinct()
        if (distinctUserUUIDs.size > 1) {
            warn { "名称 $name 同时映射到多个 User: $distinctUserUUIDs，取第一条" }
        }
        val userUUID = distinctUserUUIDs.firstOrNull() ?: return null
        return getUser(userUUID)
    }

    override fun getUserByGameUuid(playerUuid: UUID): User? {
        val matched = inGameProfileDatabaseHelper.listByUuid(playerUuid)
        val distinctUserUUIDs = matched.map { it.userUUID }.distinct()
        if (distinctUserUUIDs.size > 1) {
            warn { "UUID $playerUuid 同时映射到多个 User: $distinctUserUUIDs，取第一条" }
        }
        val userUUID = distinctUserUUIDs.firstOrNull() ?: return null
        return getUser(userUUID)
    }

    override fun getAttachedUser(player: HyperZonePlayer): User? {
        return player.attachedUser
    }

    override fun canResolveUser(userUUID: UUID): Boolean {
        return getUser(userUUID) != null
    }

    override fun resolveUser(userUUID: UUID): User {
        return getUser(userUUID)
            ?: throw IllegalStateException("未找到 User: $userUUID")
    }

    override fun canCreateUser(credential: HyperZoneCredential): Boolean {
        return getCreateBlockedReason(resolveProfileCreationCandidate(credential)) == null
    }

    /**
     * 创建 HZL User 及其初始 InGameProfile。
     *
     * 初始身份始终使用 HZL 前缀生成的游戏 UUID，绝不直接采用渠道上报 UUID。
     * 渠道提供的名称/UUID 由后续登录 attach 流程作为独立 InGameProfile 记录。
     */
    override fun createUser(credential: HyperZoneCredential): User {
        val candidate = resolveProfileCreationCandidate(credential)
        val resolvedUuid = candidate.uuid ?: defaultGameUuid(candidate.name)
        val registrationMethod = credential.loginMethod
        val registrationKey = BackendAttemptListOverrideRegistry.keyFor(
            registrationMethod,
            credential.channelId,
        )
        return createTrustedUser(
            candidate.copy(uuid = resolvedUuid),
            resolvedUuid,
            registrationMethod,
            registrationKey,
        )
    }

    fun canCreateUser(userName: String, uuid: UUID? = null): Boolean {
        return getCreateBlockedReason(userName, uuid) == null
    }

    fun createUser(userName: String, uuid: UUID? = null): User {
        val resolvedUuid = resolveRequestedUuid(userName, uuid)
        return createTrustedUser(
            InGameProfileCandidate(
                channel = "hzl",
                name = userName,
                uuid = resolvedUuid,
            ),
            resolvedUuid,
        )
    }

    fun getRenameBlockedReason(userName: String, uuid: UUID? = null): String? {
        val resolvedUuid = resolveRequestedUuid(userName, uuid)
        return validateInGameProfileCandidate(
            userUUID = null,
            candidate = InGameProfileCandidate(
                channel = "hzl",
                name = userName,
                uuid = resolvedUuid,
            ),
        )
    }

    private fun createTrustedUser(
        candidate: InGameProfileCandidate,
        resolvedUuid: UUID,
        registrationLoginMethod: HyperZoneLoginMethod? = null,
        registrationLoginMethodKey: String? = null,
    ): User {
        val normalizedCandidate = candidate.copy(name = candidate.name.trim(), uuid = resolvedUuid)
        getCreateBlockedReason(normalizedCandidate)?.let { reason ->
            throw IllegalStateException(reason)
        }

        var lastFailure: Throwable? = null
        repeat(PROFILE_INSERT_RETRIES) {
            val userUUID = UUID.randomUUID()
            try {
                return createUserWithInitialIdentity(
                    userUUID,
                    normalizedCandidate,
                    resolvedUuid,
                    registrationLoginMethod,
                    registrationLoginMethodKey,
                )
            } catch (throwable: Throwable) {
                lastFailure = throwable
            }
        }

        throw IllegalStateException(
            getCreateBlockedReason(normalizedCandidate) ?: "玩家 ${normalizedCandidate.name} 注册失败，未能创建 User",
            lastFailure,
        )
    }

    private fun createUserWithInitialIdentity(
        userUUID: UUID,
        candidate: InGameProfileCandidate,
        resolvedUuid: UUID,
        registrationLoginMethod: HyperZoneLoginMethod?,
        registrationLoginMethodKey: String?,
    ): User {
        var createdProfileId: UUID? = null
        try {
            userDatabaseHelper.insert(userUUID, registrationLoginMethod, registrationLoginMethodKey)
            val initial = inGameProfileDatabaseHelper.insert(userUUID, candidate.name, resolvedUuid)
            createdProfileId = initial.id
            userDatabaseHelper.setActiveInGameProfileId(userUUID, initial.id)

            val user = User(
                id = userUUID,
                activeInGameProfileId = initial.id,
                registrationLoginMethod = registrationLoginMethod,
                registrationLoginMethodKey = registrationLoginMethodKey,
            )
            return user
        } catch (throwable: Throwable) {
            // 回滚顺序与写入顺序相反：先删已写入的 InGameProfile，再删 User，避免留下孤儿 IGP。
            createdProfileId?.let { profileId ->
                runCatching { inGameProfileDatabaseHelper.delete(profileId) }
                    .onFailure { rollbackFailure ->
                        warn { "回滚 InGameProfile $profileId 失败: ${rollbackFailure.message}" }
                    }
            }
            runCatching { userDatabaseHelper.delete(userUUID) }
                .onFailure { rollbackFailure ->
                    warn { "回滚 User $userUUID 失败: ${rollbackFailure.message}" }
                }
            throw if (throwable is IllegalStateException) {
                throwable
            } else {
                IllegalStateException("创建档案失败: ${throwable.message}", throwable)
            }
        }
    }

    override fun attachUser(player: HyperZonePlayer, userUUID: UUID): User? {
        val user = getUser(userUUID) ?: return null
        val activeIdentity = getActiveInGameProfile(user.id)
        (player as? VelocityHyperZonePlayer)?.bindAttachedUser(user, activeIdentity)

        debugOutPreTrace {
            "userService.attachUser player=${player.getProxyPlayerOrNull()?.username ?: user.id} userUUID=${user.id} userName=${activeIdentity?.name} userGameUuid=${activeIdentity?.uuid}"
        }
        HyperZoneLoginMain.getInstance().proxy.eventManager.fire(UserAttachedEvent(player, user))
        return user
    }

    override fun resolveAuthenticatedUser(player: HyperZonePlayer): User? {
        getAttachedUser(player)?.let { return it }

        val credentials = player.getSubmittedCredentials()
        debugOutPreTrace {
            "userService.resolveAuthenticatedUser player=${player.getProxyPlayerOrNull()?.username ?: "<unbound>"} credentials=${credentials.map { "${it.javaClass.simpleName}:${it.getBoundUserUUID()}" }}"
        }
        if (credentials.isEmpty()) {
            throw IllegalStateException("玩家 ${player.getProxyPlayerOrNull()?.username ?: "<unbound>"} 尚未提交任何认证凭证，无法解析 HZL User")
        }

        val distinctUserUUIDs = credentials.mapNotNull { it.getBoundUserUUID() }.distinct()
        if (distinctUserUUIDs.isEmpty()) {
            return null
        }
        if (distinctUserUUIDs.size != 1) {
            throw IllegalStateException(
                "玩家 ${player.getProxyPlayerOrNull()?.username ?: "<unbound>"} 提交了多个冲突的 User 凭证: ${distinctUserUUIDs.joinToString()}"
            )
        }

        return getUser(distinctUserUUIDs.single())
            ?: throw IllegalStateException("玩家 ${player.getProxyPlayerOrNull()?.username ?: "<unbound>"} 的凭证指向了不存在的 User: ${distinctUserUUIDs.single()}")
    }

    fun clear(player: HyperZonePlayer) {
        (player as? VelocityHyperZonePlayer)?.clearUserCache()
    }

    fun getCreateBlockedReason(userName: String, uuid: UUID? = null): String? {
        val resolvedUuid = resolveRequestedUuid(userName, uuid)
        return getCreateBlockedReason(
            InGameProfileCandidate(channel = "hzl", name = userName, uuid = resolvedUuid)
        )
    }

    /**
     * 按与 [createUser] 完全一致的候选推导规则，判断给定凭证是否允许建档。
     */
    fun getCreateBlockedReason(credential: HyperZoneCredential): String? {
        return getCreateBlockedReason(resolveProfileCreationCandidate(credential))
    }

    private fun getCreateBlockedReason(candidate: InGameProfileCandidate): String? {
        return validateInGameProfileCandidate(userUUID = null, candidate = candidate)
    }

    override fun bindSubmittedCredentials(player: HyperZonePlayer, userUUID: UUID): User {
        val targetUser = getUser(userUUID)
            ?: throw IllegalStateException("未找到绑定码对应的 User: $userUUID")
        val credentials = player.getSubmittedCredentials()
        if (credentials.isEmpty()) {
            throw IllegalStateException("玩家 ${player.logLabel} 当前没有可绑定的凭证")
        }

        credentials.forEach { credential ->
            val boundUserUUID = credential.getBoundUserUUID()
            if (boundUserUUID != null && boundUserUUID != userUUID) {
                throw IllegalStateException(
                    "凭证 ${credential.channelId}:${credential.credentialId} 已绑定到其他 User: $boundUserUUID"
                )
            }

            credential.validateBind(userUUID)?.let { reason ->
                throw IllegalStateException(reason)
            }
        }

        credentials.forEach { credential ->
            if (credential.getBoundUserUUID() == userUUID) {
                return@forEach
            }
            if (!credential.bind(userUUID)) {
                throw IllegalStateException("绑定凭证失败: ${credential.channelId}:${credential.credentialId}")
            }
        }

        credentials.forEach { credential ->
            credential.onConsumed(userUUID)
        }

        return getUser(userUUID) ?: targetUser
    }

    override fun getInGameProfiles(userUUID: UUID): List<InGameProfile> {
        return inGameProfileDatabaseHelper.listByProfileId(userUUID)
    }

    override fun getInGameProfile(inGameProfileId: UUID): InGameProfile? {
        return inGameProfileDatabaseHelper.getById(inGameProfileId)
    }

    override fun getActiveInGameProfile(userUUID: UUID): InGameProfile? {
        val row = userDatabaseHelper.getRow(userUUID) ?: return null
        return resolveActiveInGameProfile(row)
    }

    override fun findInGameProfileByUuid(uuid: UUID): InGameProfile? {
        return inGameProfileDatabaseHelper.findByUuid(uuid)
    }

    override fun updateInGameProfileName(inGameProfileId: UUID, newName: String): InGameProfile {
        val existing = inGameProfileDatabaseHelper.getById(inGameProfileId)
            ?: throw IllegalStateException("未找到游戏内身份记录: $inGameProfileId")
        val trimmedName = newName.trim()
        if (trimmedName.isEmpty()) {
            throw IllegalStateException("游戏内名称不能为空")
        }
        if (existing.name == trimmedName) {
            return existing
        }
        val nameOwner = inGameProfileDatabaseHelper.listByNameLower(trimmedName.lowercase(Locale.ROOT))
            .firstOrNull { it.userUUID != existing.userUUID }
        if (nameOwner != null) {
            throw InGameProfileConflictException("名称 $trimmedName 已属于其他 User: ${nameOwner.userUUID}")
        }
        if (!inGameProfileDatabaseHelper.updateName(inGameProfileId, trimmedName)) {
            throw IllegalStateException("更新游戏内身份名称失败: $inGameProfileId")
        }
        return existing.copy(name = trimmedName)
    }

    override fun createInGameProfile(userUUID: UUID, candidate: InGameProfileCandidate): InGameProfile {
        userDatabaseHelper.getRow(userUUID)
            ?: throw IllegalStateException("未找到 User: $userUUID")

        val resolvedUuid = candidate.uuid ?: defaultGameUuid(candidate.name)
        validateInGameProfileCandidate(userUUID, candidate.copy(uuid = resolvedUuid))?.let { reason ->
            throw InGameProfileConflictException(reason)
        }

        val created = inGameProfileDatabaseHelper.insert(userUUID, candidate.name, resolvedUuid)
        if (userDatabaseHelper.getActiveInGameProfileId(userUUID) == null) {
            userDatabaseHelper.setActiveInGameProfileId(userUUID, created.id)
        }
        return created
    }

    override fun switchActiveInGameProfile(userUUID: UUID, inGameProfileId: UUID): InGameProfile {
        val target = inGameProfileDatabaseHelper.getById(inGameProfileId)
            ?: throw IllegalStateException("未找到游戏内身份记录: $inGameProfileId")
        if (target.userUUID != userUUID) {
            throw IllegalStateException("游戏内身份 $inGameProfileId 不属于 User $userUUID")
        }
        userDatabaseHelper.setActiveInGameProfileId(userUUID, target.id)
        return target
    }

    override fun validateInGameProfileCandidate(
        userUUID: UUID?,
        candidate: InGameProfileCandidate,
    ): String? {
        val trimmedName = candidate.name.trim()
        if (trimmedName.isEmpty()) {
            return "游戏内名称不能为空"
        }

        val resolvedUuid = candidate.uuid ?: defaultGameUuid(trimmedName)
        val uuidOwner = inGameProfileDatabaseHelper.listByUuid(resolvedUuid).firstOrNull()
        if (uuidOwner != null) {
            return "UUID $resolvedUuid 已被使用: userUUID=${uuidOwner.userUUID}"
        }

        val nameOwner = inGameProfileDatabaseHelper.listByNameLower(trimmedName.lowercase(Locale.ROOT))
            .firstOrNull { it.userUUID != userUUID }
        if (nameOwner != null) {
            return "名称 $trimmedName 已属于其他 User: ${nameOwner.userUUID}"
        }

        return null
    }

    override fun defaultGameUuid(name: String): UUID {
        return RemapUtils.genUUID(name, HyperZoneLoginMain.getCoreConfig().remap.prefix)
    }

    private fun resolveProfileCreationCandidate(credential: HyperZoneCredential): InGameProfileCandidate {
        val name = credential.getRegistrationName()
            ?: throw IllegalStateException(
                "凭证 ${credential.channelId}:${credential.credentialId} 未提供注册名，无法创建 HZL User"
            )
        val useGeneratedUuid = HyperZoneLoginMain.getCoreConfig().remap.useHzlUuidAsDefaultIdentity
        val uuid = if (useGeneratedUuid) {
            defaultGameUuid(name)
        } else {
            resolveRequestedUuid(name, credential.getSuggestedGameUuid())
        }
        return InGameProfileCandidate(
            channel = credential.channelId,
            name = name,
            uuid = uuid,
        )
    }

    private fun resolveRequestedUuid(userName: String, uuid: UUID?): UUID {
        return uuid ?: defaultGameUuid(userName)
    }

    /**
     * 解析当前活动 InGameProfile。
     *
     * 该函数只读，不修改数据库：活动指针无效或缺失时回退到该 User 的第一条记录，
     * 但不会在读路径中写回修正指针（指针修正只由显式写入流程负责）。
     */
    private fun resolveActiveInGameProfile(row: UserRow): InGameProfile? {
        val explicit = row.activeInGameProfileId?.let(inGameProfileDatabaseHelper::getById)
        if (explicit != null && explicit.userUUID == row.id) {
            return explicit
        }

        return inGameProfileDatabaseHelper.listByProfileId(row.id).firstOrNull()
    }

    override fun updateRegistrationLoginMethod(
        userUUID: UUID,
        registrationLoginMethod: HyperZoneLoginMethod,
        registrationLoginMethodKey: String?,
    ) {
        userDatabaseHelper.updateRegistrationLoginMethod(
            userUUID,
            registrationLoginMethod,
            registrationLoginMethodKey,
        )
    }

    override fun syncRegistrationLoginMethodFromSession(player: HyperZonePlayer) {
        val velocityPlayer = player as? VelocityHyperZonePlayer ?: return
        if (!velocityPlayer.registrationCreatedThisSession) return
        val user = player.attachedUser ?: return
        val method = player.loginMethod ?: return
        val key = BackendAttemptListOverrideRegistry.keyFor(method, player.authChannelId)
        updateRegistrationLoginMethod(user.id, method, key)
        val updated = getUser(user.id) ?: return
        velocityPlayer.bindAttachedUser(updated, player.activeInGameProfile)
    }

    /**
     * 将 [sourceUserUUID] 聚合到 [targetUserUUID]。
     *
     * 执行顺序固定：
     * 1. 同步调用模块 [icu.h2l.api.profile.UserMergeHandler]，迁移渠道账号绑定；
     * 2. 把 source 的 InGameProfile 全部改挂到 target；
     * 3. target 原本没有活动身份时，沿用 source 的活动身份；
     * 4. 处理绑定码（target 已有则丢弃 source，否则迁移）；
     * 5. 删除 source User。
     *
     * 任一模块处理器抛错都会中止合并，且不会删除 source。
     */
    override fun mergeUsers(sourceUserUUID: UUID, targetUserUUID: UUID): User {
        if (sourceUserUUID == targetUserUUID) {
            throw IllegalArgumentException("不能将 User 合并到自身: $sourceUserUUID")
        }
        val source = getUser(sourceUserUUID)
            ?: throw IllegalStateException("未找到待合并的源 User: $sourceUserUUID")
        val target = getUser(targetUserUUID)
            ?: throw IllegalStateException("未找到合并目标的 User: $targetUserUUID")

        val sourceActiveIdentity = getActiveInGameProfile(source.id)
        val targetHadActiveIdentity = getActiveInGameProfile(target.id) != null

        UserMergeHandlerRegistry.getHandlers().forEach { handler ->
            try {
                handler.migrateUserBindings(source.id, target.id)
            } catch (throwable: Throwable) {
                throw IllegalStateException(
                    "User 合并失败：模块 ${handler.handlerId} 迁移绑定关系时出错",
                    throwable,
                )
            }
        }

        inGameProfileDatabaseHelper.reassignUser(source.id, target.id)

        val sourceRegistrationMethod = source.registrationLoginMethod
        if (target.registrationLoginMethod == null && sourceRegistrationMethod != null) {
            userDatabaseHelper.updateRegistrationLoginMethod(
                target.id,
                sourceRegistrationMethod,
                source.registrationLoginMethodKey,
            )
        }

        if (!targetHadActiveIdentity && sourceActiveIdentity != null) {
            userDatabaseHelper.setActiveInGameProfileId(target.id, sourceActiveIdentity.id)
        }

        val sourceCode = bindingCodeStore.findCode(source.id)
        if (sourceCode != null) {
            if (bindingCodeStore.findCode(target.id) == null) {
                if (!bindingCodeStore.reassignUser(source.id, target.id)) {
                    throw IllegalStateException("User 合并失败：无法迁移绑定码 $sourceCode")
                }
            } else if (!bindingCodeStore.delete(source.id)) {
                throw IllegalStateException("User 合并失败：无法清理源 User 的绑定码 $sourceCode")
            }
        }

        if (!userDatabaseHelper.delete(source.id)) {
            throw IllegalStateException("User 合并失败：无法删除源 User $sourceUserUUID")
        }

        debugOutPreTrace {
            "userService.mergeUsers source=${source.id} target=${target.id} " +
                "movedActiveInGameProfile=${if (targetHadActiveIdentity) "keep-target" else sourceActiveIdentity?.id}"
        }

        return getUser(target.id)
            ?: throw IllegalStateException("User 合并后无法读取目标 User: $targetUserUUID")
    }
}
