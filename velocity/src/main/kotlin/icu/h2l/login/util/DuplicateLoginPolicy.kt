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

/**
 * 当前 Velocity / Velocity-CTD 的重复登录策略快照。
 *
 * - 官方 Velocity：`kick-existing-players` 只在 online-mode 下生效（配置字段对应
 *   `isOnlineModeKickExistingPlayers()`），没有 check-ip 选项；
 * - Velocity-CTD：`isKickExistingPlayers()` 在在线/离线模式都生效，并额外提供
 *   `isKickExistingPlayersCheckIp()`；开启 check-ip 时，只有新连接 IP 与旧会话一致才允许顶号，
 *   否则拒绝新连接（旧会话保留）。
 */
internal data class DuplicateLoginPolicy(
    val kickExisting: Boolean,
    val checkIp: Boolean,
) {
    /**
     * 根据新连接与所有冲突会话的 IP 判断是否允许踢出旧会话。
     *
     * @param newIp 新会话远端 IP；null 表示无法确定
     * @param existingIps 所有将被踢出的旧会话远端 IP
     */
    fun canKickExisting(newIp: String?, existingIps: List<String?>): Boolean {
        if (!kickExisting) return false
        if (!checkIp) return true
        if (newIp.isNullOrBlank()) return false
        return existingIps.isNotEmpty() && existingIps.all { existingIp ->
            !existingIp.isNullOrBlank() && existingIp == newIp
        }
    }

    companion object {
        private const val CTD_KICK_METHOD = "isKickExistingPlayers"
        private const val CTD_CHECK_IP_METHOD = "isKickExistingPlayersCheckIp"
        private const val OFFICIAL_KICK_METHOD = "isOnlineModeKickExistingPlayers"
        private const val OFFICIAL_ONLINE_MODE_METHOD = "isOnlineMode"

        fun fromConfiguration(configuration: Any?): DuplicateLoginPolicy {
            if (configuration == null) {
                return DuplicateLoginPolicy(kickExisting = false, checkIp = false)
            }

            val ctdKick = readBoolean(configuration, CTD_KICK_METHOD)
            val officialKick = readBoolean(configuration, OFFICIAL_KICK_METHOD)
            val officialOnlineMode = readBoolean(configuration, OFFICIAL_ONLINE_MODE_METHOD)
            val kickExisting = when {
                // CTD 的 kick-existing-players 同时适用于在线/离线模式。
                ctdKick != null -> ctdKick
                // 官方 Velocity 的文档语义：仅在线模式且开启开关时才会踢出旧会话。
                officialKick != null -> officialKick && (officialOnlineMode != false)
                else -> false
            }
            val checkIp = readBoolean(configuration, CTD_CHECK_IP_METHOD) ?: false
            return DuplicateLoginPolicy(kickExisting = kickExisting, checkIp = checkIp)
        }

        private fun readBoolean(target: Any, methodName: String): Boolean? {
            val method = target.javaClass.methods.firstOrNull { method ->
                method.name == methodName && method.parameterCount == 0
            } ?: return null
            return runCatching { method.invoke(target) as? Boolean }.getOrNull()
        }
    }
}
