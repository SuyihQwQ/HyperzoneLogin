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

package icu.h2l.api.event.auth

import com.velocitypowered.api.event.annotation.AwaitingEvent
import com.velocitypowered.api.proxy.Player
import icu.h2l.api.player.HyperZonePlayer

/**
 * 等待区 `/rename` 修改当前会话待建档注册名后触发的通知事件。
 *
 * 该事件只由核心 `/rename` 在以下条件全部满足时触发：
 * - 玩家仍在等待区；
 * - 玩家尚未 attach 正式 User；
 * - 当前会话存在待建档上下文；
 * - 新名称已通过 `canCreateUser` 检查。
 *
 * 事件语义是“当前等待区会话的临时待建档注册名已变更”，
 * 监听器可以据此同步模块侧的待认证/待绑定状态，
 * 但不得在事件中改写已落库的正式 User、InGameProfile 或渠道绑定关系。
 *
 * @property proxyPlayer 当前代理层玩家对象
 * @property hyperZonePlayer 当前登录态玩家对象
 * @property oldName 变更前的待建档注册名（可能为空）
 * @property newName 变更后的待建档注册名
 */
@AwaitingEvent
class LoginRenameEvent(
    val proxyPlayer: Player,
    val hyperZonePlayer: HyperZonePlayer,
    val oldName: String?,
    val newName: String,
)
