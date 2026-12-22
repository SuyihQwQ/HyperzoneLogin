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

package icu.h2l.login.auth.offline.listener

import com.velocitypowered.api.event.Subscribe
import icu.h2l.api.event.connection.ResolveLoginSuccessIdentityEvent
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.offline.db.OfflineAuthRepository
import java.util.Locale

/**
 * 离线渠道登录成功身份预解析。
 *
 * 当离线登录名已经绑定到某个 User 时，等待区桥接流程可以在发出登录成功包之前直接采用该
 * User 的活动 InGameProfile 身份，从而让客户端实体 UUID 与 attach 后转发到后端的 UUID 一致。
 * 这解决离线账号通过 `/bindcode use` 绑定到其他 UUID 档案后出现的 tab 同名双条目与
 * 旁观无法穿墙问题；密码校验仍由 `/login` 完成，本监听器只读既有绑定关系。
 */
class OfflineLoginIdentityResolveListener(
    private val repository: OfflineAuthRepository,
    private val userService: HyperZoneUserService,
) {
    @Subscribe
    fun onResolveLoginSuccessIdentity(event: ResolveLoginSuccessIdentityEvent) {
        // 仅处理离线模式连接，避免在线/Floodgate 玩家在等待区被同名离线账号误解析。
        if (event.hyperZonePlayer.isOnlinePlayer) {
            return
        }
        val loginName = event.loginIdentity.name.trim()
        if (loginName.isEmpty()) {
            return
        }
        val entry = repository.getByName(loginName.lowercase(Locale.ROOT)) ?: return
        val user = userService.getUser(entry.userUUID) ?: return
        val active = userService.getActiveInGameProfile(user.id) ?: return
        val resolved = ClientLoginIdentity(active.name, active.uuid)
        if (resolved.uuid == event.loginIdentity.uuid && resolved.name == event.loginIdentity.name) {
            return
        }
        event.resolve(resolved)
    }
}
