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

package icu.h2l.api.player

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 原始基岩/网易皮肤桥（`hzl:skin`）的短期处理状态。
 *
 * GeyserNetease 在登录完成后的 CONFIGURATION 阶段发送 `hzl:skin` 原始 PNG，HZL 需要异步调用
 * MineSkin 换取带签名的 textures。核心在放行玩家到目标服前需要知道：
 * - 是否已经收到原始皮肤包（未收到可能是 persona/无皮肤，不能一直等）；
 * - 原始皮肤是否已处理完成/失败（完成或失败后应尽快放行，避免无意义等待）。
 *
 * 状态按玩家初始登录身份 UUID（`HyperZonePlayer.loginIdentity.uuid`）索引，短生命周期：
 * 登录完成后由核心轮询；玩家断线时由 profile-skin 清理。
 */
object ProfileSkinReadinessRegistry {
    enum class State {
        /** 已收到 `hzl:skin` 原始 PNG，正在异步处理（MineSkin 上传/查缓存）。 */
        RECEIVED,

        /** 皮肤已生成/命中缓存并写入代理档案，可放行。 */
        COMPLETED,

        /** 处理失败（MineSkin 不可用/限流/图片无效等），本次登录不再等待。 */
        FAILED,
    }

    private val states = ConcurrentHashMap<UUID, State>()

    fun markReceived(playerUuid: UUID) {
        states[playerUuid] = State.RECEIVED
    }

    fun markCompleted(playerUuid: UUID) {
        states[playerUuid] = State.COMPLETED
    }

    fun markFailed(playerUuid: UUID) {
        states[playerUuid] = State.FAILED
    }

    fun state(playerUuid: UUID): State? = states[playerUuid]

    fun isReceived(playerUuid: UUID): Boolean {
        return state(playerUuid) == State.RECEIVED
    }

    fun isFinished(playerUuid: UUID): Boolean {
        return state(playerUuid) == State.COMPLETED || state(playerUuid) == State.FAILED
    }

    fun clear(playerUuid: UUID) {
        states.remove(playerUuid)
    }

    fun clearAll() {
        states.clear()
    }
}
