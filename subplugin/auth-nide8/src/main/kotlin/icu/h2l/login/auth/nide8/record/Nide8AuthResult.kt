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

package icu.h2l.login.auth.nide8.record

import com.velocitypowered.api.util.GameProfile

/**
 * Nide8验证结果
 */
sealed class Nide8AuthResult {
    /**
     * 验证成功
     */
    data class Success(
        val profile: GameProfile,
        val entryId: String,
        val serverUrl: String
    ) : Nide8AuthResult()

    /**
     * 验证失败
     */
    data class Failed(
        val reason: Nide8FailureReason,
        val statusCode: Int? = null
    ) : Nide8AuthResult()

    /**
     * 验证超时
     */
    data object Timeout : Nide8AuthResult()

    /**
     * 没有配置的Entry
     */
    data object NoEntriesConfigured : Nide8AuthResult()

    val isSuccess: Boolean
        get() = this is Success
}
