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

package icu.h2l.api.event.connection

import com.velocitypowered.api.event.annotation.AwaitingEvent
import icu.h2l.api.player.ClientLoginIdentity
import icu.h2l.api.player.HyperZonePlayer

/**
 * 等待区桥接流程在写出 `ServerLoginSuccessPacket` 之前触发。
 *
 * 桥接流程默认把客户端登录身份设为 [loginIdentity]；但如果当前渠道账号**已经绑定**到某个
 * 已有档案，且该档案的活动 InGameProfile 与 [loginIdentity] 不同（常见于离线账号通过
 * `/bindcode use` 绑定到其他 UUID 的档案），客户端会以旧身份进入等待区，attach 后却以
 * 新身份转发到后端，造成客户端/服务端实体 UUID 不一致（tab 同名双条目、旁观无法穿墙）。
 *
 * 认证模块可在能够确定“认证成功后必定 attach 到同一活动 InGameProfile”时调用
 * [resolve]，让本次登录成功包直接使用正式档案身份，从而保持客户端与服务端身份一致。
 *
 * 监听器不得在此阶段做密码校验/建档/绑定等写操作；只允许查询既有绑定关系。
 */
@AwaitingEvent
class ResolveLoginSuccessIdentityEvent(
    val hyperZonePlayer: HyperZonePlayer,
    val loginIdentity: ClientLoginIdentity,
) {
    /**
     * 监听器解析出的正式登录成功身份；未解析时为 null。
     */
    var resolvedIdentity: ClientLoginIdentity? = null
        private set

    /**
     * 提供正式登录成功身份。多个监听器给出不同结果时以第一个为准。
     */
    fun resolve(identity: ClientLoginIdentity) {
        if (resolvedIdentity == null) {
            resolvedIdentity = identity
        }
    }
}
