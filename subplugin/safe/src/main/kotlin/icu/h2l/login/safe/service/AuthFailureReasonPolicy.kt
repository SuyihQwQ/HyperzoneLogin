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

package icu.h2l.login.safe.service

import icu.h2l.api.event.auth.AuthenticationFailureEvent

/**
 * 认证失败原因分类策略。
 *
 * 只有“凭证错误”类失败才计入 IP 冷却，避免把非密码失败误判为暴力破解：
 * - 计入：[AuthenticationFailureEvent.Reason.INVALID_CREDENTIALS]、
 *   [AuthenticationFailureEvent.Reason.TOTP_INVALID]；
 * - 排除：`RATE_LIMITED`（已限流）、`TOTP_REQUIRED`（等待输入二步验证码）、
 *   `SESSION_REJECTED`（自动登录会话失效）、`REMOTE_REJECTED`（远端服务拒绝/异常）、
 *   `TIMEOUT`、`NO_PROVIDERS`、`PLAYER_STATE_REJECTED`、`UNKNOWN`。
 *
 * 分类集合可在构造时显式覆盖，便于测试或后续扩展。
 */
class AuthFailureReasonPolicy(
    private val countedReasons: Set<AuthenticationFailureEvent.Reason> = DEFAULT_COUNTED_REASONS,
) {
    fun shouldCount(reason: AuthenticationFailureEvent.Reason): Boolean = reason in countedReasons

    companion object {
        val DEFAULT_COUNTED_REASONS: Set<AuthenticationFailureEvent.Reason> = setOf(
            AuthenticationFailureEvent.Reason.INVALID_CREDENTIALS,
            AuthenticationFailureEvent.Reason.TOTP_INVALID,
        )
    }
}
