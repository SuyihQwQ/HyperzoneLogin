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

package icu.h2l.login.auth.offline.service

import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.profile.HyperZoneCredential
import icu.h2l.api.util.IPropertiesHolder
import icu.h2l.api.util.PropertiesHolder
import icu.h2l.login.auth.offline.OfflineAuthMessages
import icu.h2l.login.auth.offline.db.OfflineAuthRepository
import icu.h2l.login.auth.offline.util.ExtraUuidUtils
import java.util.*
import java.util.concurrent.atomic.AtomicReference

class OfflineHyperZoneCredential(
    private val repository: OfflineAuthRepository,
    private val pendingRegistrations: PendingOfflineRegistrationManager,
    private val registrationName: String,
    private val normalizedName: String,
    knownUserUUID: UUID? = null,
    private val pendingRegistrationId: UUID? = null,
    private val passProfileCreateUuid: Boolean = false,
) : HyperZoneCredential, IPropertiesHolder by PropertiesHolder() {
    /**
     * 已确认的绑定结果。
     *
     * 对于待绑定凭证（[pendingRegistrationId] 非空），在完成 [bind] 之前不得按名称回查
     * `offline_auth`，否则一旦存在同名记录（例如改名撞到已有账号），会误把他人 User 当作
     * 本凭证的绑定目标。
     */
    private val boundUserUUID = AtomicReference(knownUserUUID)

    override val channelId: String = CHANNEL_ID
    override val credentialId: String = pendingRegistrationId?.toString() ?: normalizedName

    override val loginMethod: HyperZoneLoginMethod = HyperZoneLoginMethod(
        kind = HyperZoneLoginMethodKind.OFFLINE,
    )

    override fun getRegistrationName(): String = registrationName

    override fun getBoundUserUUID(): UUID? {
        boundUserUUID.get()?.let { return it }
        if (pendingRegistrationId != null) {
            return null
        }
        return repository.getByName(effectiveNormalizedName())?.userUUID
    }

    override fun getSuggestedGameUuid(): UUID? {
        if (!passProfileCreateUuid) {
            return null
        }

        return ExtraUuidUtils.getNormalOfflineUUID(normalizedName)
    }

    override fun validateBind(userUUID: UUID): String? {
        val currentName = effectiveNormalizedName()
        val entry = repository.getByName(currentName)
        val currentUserUUID = entry?.userUUID
        if (currentUserUUID != null && currentUserUUID != userUUID) {
            return OfflineAuthMessages.bindingAlreadyBoundOtherUser(currentName, currentUserUUID)
        }

        val existingByProfile = repository.getByProfileId(userUUID)
        if (existingByProfile != null && !existingByProfile.name.equals(currentName, ignoreCase = true)) {
            return OfflineAuthMessages.bindingTargetHasOtherOffline(existingByProfile.name)
        }

        if (currentUserUUID == null && pendingRegistrationId != null && pendingRegistrations.get(pendingRegistrationId) == null) {
            return OfflineAuthMessages.BINDING_PENDING_MISSING
        }

        if (currentUserUUID == null && pendingRegistrationId == null) {
            return OfflineAuthMessages.BINDING_PENDING_MISSING_CREDENTIAL
        }

        return null
    }

    override fun bind(userUUID: UUID): Boolean {
        val currentUserUUID = getBoundUserUUID()
        if (currentUserUUID == userUUID) {
            pendingRegistrationId?.let(pendingRegistrations::remove)
            boundUserUUID.set(userUUID)
            return true
        }
        if (currentUserUUID != null) {
            return false
        }

        val registrationId = pendingRegistrationId ?: return false
        val pendingRegistration = pendingRegistrations.consume(registrationId) ?: return false
        val created = repository.create(
            name = pendingRegistration.normalizedName,
            passwordHash = pendingRegistration.passwordHash,
            hashFormat = pendingRegistration.hashFormat,
            userUUID = userUUID,
            email = pendingRegistration.email
        )
        if (created) {
            boundUserUUID.set(userUUID)
            return true
        }

        pendingRegistrations.put(pendingRegistration)
        if (repository.getByName(effectiveNormalizedName())?.userUUID == userUUID) {
            boundUserUUID.set(userUUID)
            return true
        }
        return false
    }

    /**
     * 只删除当前离线认证名称与 User 完全匹配的绑定。
     *
     * 禁止在这里删除 HZL User、删除或切换 InGameProfile，或触发重新建档。
     */
    override fun unbind(userUUID: UUID): Boolean {
        return repository.deleteByNameAndProfile(effectiveNormalizedName(), userUUID)
    }

    /**
     * 创建一个新名称的凭证副本，同时同步更新 [PendingOfflineRegistrationManager] 中的待绑定数据。
     *
     * 旧凭证保持不变；调用方应先销毁旧凭证，再提交返回的新凭证。
     */
    fun withNewName(newName: String): OfflineHyperZoneCredential {
        val newNormalizedName = newName.lowercase(Locale.ROOT)
        pendingRegistrationId?.let { id ->
            pendingRegistrations.rename(id, newNormalizedName)
        }
        return OfflineHyperZoneCredential(
            repository = repository,
            pendingRegistrations = pendingRegistrations,
            registrationName = newName,
            normalizedName = newNormalizedName,
            knownUserUUID = boundUserUUID.get(),
            pendingRegistrationId = pendingRegistrationId,
            passProfileCreateUuid = passProfileCreateUuid,
        )
    }

    override fun withRegistrationName(newRegistrationName: String): OfflineHyperZoneCredential {
        return withNewName(newRegistrationName)
    }

    @Suppress("unused")
    internal fun pendingRegistrationIdOrNull(): UUID? {
        return pendingRegistrationId
    }

    @Suppress("unused")
    internal fun matchesNormalizedName(candidate: String): Boolean {
        return effectiveNormalizedName().equals(candidate, ignoreCase = true)
    }

    private fun effectiveNormalizedName(): String {
        val registrationId = pendingRegistrationId ?: return normalizedName
        return pendingRegistrations.get(registrationId)?.normalizedName ?: normalizedName
    }

    companion object {
        private const val CHANNEL_ID = "offline"
    }
}
