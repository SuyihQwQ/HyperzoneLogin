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

package icu.h2l.login.util

import icu.h2l.api.player.BackendAttemptListOverrideRegistry
import icu.h2l.api.player.HyperZonePlayer

/**
 * 按登录方式解析「后端尝试列表覆盖」配置。
 *
 * 具体配置分散在各个登录方式自己的配置里（auth-yggd 各 entry / auth-floodgate /
 * auth-offline / floodgate-gn），由对应模块通过 [BackendAttemptListOverrideRegistry]
 * 注册其当前配置的 provider。
 */
internal object BackendAttemptListOverride {
    fun resolve(hyperPlayer: HyperZonePlayer?): List<String>? =
        BackendAttemptListOverrideRegistry.resolveServers(hyperPlayer)

    /**
     * 当前会话实际使用的尝试列表：按登录方式配置覆盖优先，其次 GeyserNetease 房间下发的
     * [HyperZonePlayer.backendAttempts]（`hzl:backend-route`），默认空列表（走 Velocity 原逻辑）。
     */
    fun resolveAttempts(hyperPlayer: HyperZonePlayer?): List<String> {
        return resolve(hyperPlayer) ?: hyperPlayer?.backendAttempts.orEmpty()
    }

    /** 当前登录方式是否显式关闭了覆盖（此时不使用任何 hzl:backend-route 回退）。 */
    fun isExplicitlyDisabled(hyperPlayer: HyperZonePlayer?): Boolean =
        BackendAttemptListOverrideRegistry.isExplicitlyDisabled(hyperPlayer)
}
