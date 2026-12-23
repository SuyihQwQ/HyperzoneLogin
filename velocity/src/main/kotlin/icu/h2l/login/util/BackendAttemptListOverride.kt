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

import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.config.VServerConfig

/**
 * 按登录方式解析「后端尝试列表覆盖」配置。
 *
 * - `enabled = false`：返回 null，调用方继续使用 Velocity 原生尝试列表
 *   （`attempt-connection-order` / forced-hosts）。
 * - `enabled = true`：按 [HyperZoneLoginMethodKind] 取对应列表；空列表/未知方式时仍回退原逻辑。
 *
 * 该配置只影响初始目标服（后端）的选择顺序，不改变认证服自身的地址。
 */
internal object BackendAttemptListOverride {
    fun resolve(hyperPlayer: HyperZonePlayer?): List<String>? {
        val config = runCatching {
            HyperZoneLoginMain.getCoreConfig().vServer.backendAttemptListOverride
        }.getOrNull() ?: return null
        return listFor(hyperPlayer?.loginMethod?.kind, config)
    }

    /**
     * 当前会话实际使用的尝试列表：配置覆盖优先，其次 GeyserNetease 房间下发的
     * [HyperZonePlayer.backendAttempts]（`hzl:backend-route`），默认空列表（走 Velocity 原逻辑）。
     */
    fun resolveAttempts(hyperPlayer: HyperZonePlayer?): List<String> {
        return resolve(hyperPlayer) ?: hyperPlayer?.backendAttempts.orEmpty()
    }

    internal fun listFor(
        kind: HyperZoneLoginMethodKind?,
        config: VServerConfig.BackendAttemptListOverrideConfig,
    ): List<String>? {
        if (!config.enabled) {
            return null
        }
        val raw = when (kind) {
            HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL -> config.yggdrasilOfficial
            HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE -> config.yggdrasilSkinSite
            HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL -> config.floodgateInternational
            HyperZoneLoginMethodKind.FLOODGATE_NETEASE -> config.floodgateNetease
            HyperZoneLoginMethodKind.OFFLINE -> config.offline
            null -> return null
        }
        val cleaned = raw.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        return cleaned.ifEmpty { null }
    }
}
