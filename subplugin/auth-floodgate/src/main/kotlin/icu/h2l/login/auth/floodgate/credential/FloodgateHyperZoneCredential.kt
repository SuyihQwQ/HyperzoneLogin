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

package icu.h2l.login.auth.floodgate.credential

import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.profile.HyperZoneCredential
import icu.h2l.api.util.IPropertiesHolder
import icu.h2l.api.util.PropertiesHolder
import icu.h2l.login.auth.floodgate.db.FloodgateAuthRepository
import icu.h2l.login.auth.floodgate.service.FloodgateAutoBindGuard
import java.util.*

class FloodgateHyperZoneCredential(
    private val repository: FloodgateAuthRepository,
    private val trustedName: String,
    private val trustedUuid: UUID,
    private val xuid: Long,
    private val suggestedProfileCreateUuid: UUID?,
    private val knownUserUUID: UUID? = null,
    private val loginMethodOverride: HyperZoneLoginMethod? = null,
) : HyperZoneCredential, IPropertiesHolder by PropertiesHolder() {
    override val channelId: String = CHANNEL_ID
    override val credentialId: String = trustedUuid.toString()

    // GN（GeyserNetease）标记由独立 floodgate-gn 模块的 hzl:client-type 处理器覆盖登录方式，
    // auth-floodgate 本体只提供 Floodgate 默认的“国际基岩版”凭证；构造时可由会话登录方式覆盖。
    override val loginMethod: HyperZoneLoginMethod = loginMethodOverride ?: HyperZoneLoginMethod(
        kind = HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL,
    )

    override fun getRegistrationName(): String = trustedName

    override fun getBoundUserUUID(): UUID? {
        return knownUserUUID ?: repository.findProfileIdByXuid(xuid)
    }

    override fun getSuggestedGameUuid(): UUID? {
        return suggestedProfileCreateUuid
    }

    override fun validateBind(userUUID: UUID): String? {
        val currentUserUUID = getBoundUserUUID()
        if (currentUserUUID != null && userUUID != currentUserUUID) {
            return "Floodgate 凭证 $trustedName($xuid) 已绑定到其他 User: $currentUserUUID"
        }
        return null
    }

    /**
     * 将当前 XUID 显式绑定到指定 User。
     *
     * 先只读查询现有绑定：
     * - 无绑定且目标 User 未被其他 XUID 占用：显式 create；
     * - 已绑定同一 User：仅在名称变化时显式 update；
     * - 已绑定其他 User 或目标 User 已绑定其他 XUID：拒绝，不做静默改写。
     */
    override fun bind(userUUID: UUID): Boolean {
        val existingByXuid = repository.getByXuid(xuid)
        if (existingByXuid != null) {
            if (existingByXuid.userUUID != userUUID) {
                return false
            }
            if (existingByXuid.name != trustedName && !repository.updateEntryName(xuid, trustedName)) {
                return false
            }
            repository.updateGameUuid(xuid, trustedUuid)
            FloodgateAutoBindGuard.clear(xuid)
            return true
        }

        val existingByProfile = repository.getByProfileId(userUUID)
        if (existingByProfile != null && existingByProfile.xuid != xuid) {
            return false
        }
        if (!repository.create(trustedName, xuid, userUUID)) {
            return false
        }
        repository.updateGameUuid(xuid, trustedUuid)
        FloodgateAutoBindGuard.clear(xuid)
        return true
    }

    /**
     * 只删除当前 XUID 与 User 的 Floodgate 绑定。
     *
     * 禁止在这里删除 HZL User、删除或切换 InGameProfile，或触发重新建档。
     */
    override fun unbind(userUUID: UUID): Boolean {
        val removed = repository.deleteByXuid(xuid, userUUID)
        if (removed) {
            // 显式解绑后抑制下一次登录按 Floodgate UUID 自动绑回原档案。
            FloodgateAutoBindGuard.suppress(xuid)
        }
        return removed
    }

    fun matches(uuid: UUID): Boolean {
        return trustedUuid == uuid
    }

    /**
     * 创建一个新显示名称的凭证副本，用于 Rename 流程。
     *
     * Floodgate UUID 由 Mojang 分配，不受 rename 影响；
     * 仅更新显示给 User 服务的注册名。
     */
    fun withNewName(newName: String): FloodgateHyperZoneCredential {
        return FloodgateHyperZoneCredential(
            repository = repository,
            trustedName = newName,
            trustedUuid = trustedUuid,
            xuid = xuid,
            suggestedProfileCreateUuid = suggestedProfileCreateUuid,
            knownUserUUID = knownUserUUID,
            loginMethodOverride = loginMethodOverride,
        )
    }

    override fun withRegistrationName(newRegistrationName: String): FloodgateHyperZoneCredential {
        return withNewName(newRegistrationName)
    }

    companion object {
        private const val CHANNEL_ID = "floodgate"
    }
}

