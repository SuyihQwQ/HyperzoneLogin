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

package icu.h2l.login.auth.online.credential

import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.profile.HyperZoneCredential
import icu.h2l.api.util.IPropertiesHolder
import icu.h2l.api.util.PropertiesHolder
import icu.h2l.login.auth.online.db.EntryBindingStore
import icu.h2l.login.auth.online.service.YggdrasilUnbindGuard
import icu.h2l.login.auth.online.util.ChannelIdUtil
import java.util.*

/**
 * Yggdrasil 渠道凭证。
 *
 * [authenticatedName] 是 Yggdrasil 认证返回的渠道名称，也是写入入口表的名称；
 * [registrationName] 是当前等待区会话“若要新建 User”时使用的待建档注册名，
 * `/rename` 只允许通过 [withRegistrationName] 生成新凭证实例修改它，
 * 不会改写已落库的正式绑定。
 */
class YggdrasilHyperZoneCredential(
    private val entryDatabaseHelper: EntryBindingStore,
    private val entryId: String,
    private val authenticatedName: String,
    private val authenticatedUUID: UUID,
    private val suggestedProfileCreateUuid: UUID?,
    private val knownUserUUID: UUID? = null,
    private val registrationName: String = authenticatedName,
    private val entryName: String = entryId,
    private val official: Boolean = false,
    private val channelIdOverride: String? = null,
    private val loginMethodOverride: HyperZoneLoginMethod? = null,
) : HyperZoneCredential, IPropertiesHolder by PropertiesHolder() {
    override val channelId: String = channelIdOverride?.trim()?.takeIf { it.isNotEmpty() }
        ?: ChannelIdUtil.getChannelId(entryId)
    override val credentialId: String = "$entryId:$authenticatedUUID"

    override val loginMethod: HyperZoneLoginMethod = loginMethodOverride ?: HyperZoneLoginMethod(
        kind = if (official) HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL else HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE,
        detail = entryName,
    )

    init {
        setProperty(YGGDRASIL_ENTRY_ID_PROPERTY, entryId)
    }

    override fun getRegistrationName(): String = registrationName

    override fun getBoundUserUUID(): UUID? {
        return knownUserUUID ?: entryDatabaseHelper.findEntryByUuid(entryId, authenticatedUUID)
    }

    override fun getSuggestedGameUuid(): UUID? {
        return suggestedProfileCreateUuid
    }

    override fun validateBind(userUUID: UUID): String? {
        val records = entryDatabaseHelper.findEntriesByUuid(entryId, authenticatedUUID)
        val conflicting = records.map { it.userUUID }.distinct().firstOrNull { it != userUUID }
        if (conflicting != null) {
            return "Yggdrasil 凭证 $credentialId 已绑定到其他 User: $conflicting"
        }
        return null
    }

    /**
     * 将当前入口 + 渠道 UUID 显式绑定到指定 User。
     *
     * 先只读查询现有绑定：不存在则 create；已绑定同一 User 时仅在渠道名称变化时显式 update；
     * 已绑定其他 User 则拒绝。不会修改 HZL User 或 InGameProfile。
     */
    override fun bind(userUUID: UUID): Boolean {
        val existing = entryDatabaseHelper.findEntriesByUuid(entryId, authenticatedUUID)
        if (existing.isEmpty()) {
            val created = entryDatabaseHelper.createEntry(
                entryId = entryId,
                name = authenticatedName,
                uuid = authenticatedUUID,
                pid = userUUID
            )
            if (created) {
                YggdrasilUnbindGuard.clear(entryId, authenticatedUUID)
            }
            return created
        }
        if (existing.any { it.userUUID != userUUID }) {
            return false
        }
        if (existing.all { it.name == authenticatedName }) {
            YggdrasilUnbindGuard.clear(entryId, authenticatedUUID)
            return true
        }
        val updated = entryDatabaseHelper.updateEntryName(
            entryId = entryId,
            uuid = authenticatedUUID,
            newName = authenticatedName
        )
        if (updated) {
            YggdrasilUnbindGuard.clear(entryId, authenticatedUUID)
        }
        return updated
    }

    /**
     * 只删除当前入口 + UUID + User 完全匹配的 Yggdrasil 绑定。
     *
     * 禁止在这里删除 HZL User、删除或切换 InGameProfile，或触发重新建档。
     */
    override fun unbind(userUUID: UUID): Boolean {
        val removed = entryDatabaseHelper.deleteEntry(entryId, authenticatedUUID, userUUID)
        if (removed) {
            // 显式解绑后抑制下一次登录按联动组自动绑回原 User。
            YggdrasilUnbindGuard.suppress(entryId, authenticatedUUID)
        }
        return removed
    }

    /**
     * 返回一个应用了新待建档注册名的新凭证实例。
     *
     * 只修改临时注册名；渠道认证名、渠道 UUID、建议游戏 UUID 与已知绑定均保持不变，
     * 不会篡改已落库的正式绑定。
     */
    override fun withRegistrationName(newRegistrationName: String): YggdrasilHyperZoneCredential {
        return YggdrasilHyperZoneCredential(
            entryDatabaseHelper = entryDatabaseHelper,
            entryId = entryId,
            authenticatedName = authenticatedName,
            authenticatedUUID = authenticatedUUID,
            suggestedProfileCreateUuid = suggestedProfileCreateUuid,
            knownUserUUID = knownUserUUID,
            registrationName = newRegistrationName,
            entryName = entryName,
            official = official,
            channelIdOverride = channelIdOverride,
            loginMethodOverride = loginMethodOverride,
        )
    }

    companion object {
        public const val YGGDRASIL_ENTRY_ID_PROPERTY = "yggdrasil-entry-id"
    }
}
