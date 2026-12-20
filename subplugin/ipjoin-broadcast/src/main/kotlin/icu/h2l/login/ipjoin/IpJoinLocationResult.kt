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

package icu.h2l.login.ipjoin

/**
 * 一次 IP 归属地查询的结果。
 */
sealed interface IpJoinLocationResult {
    /** 查询成功，[location] 为按配置格式化后的归属地文本。 */
    data class Found(val location: String) : IpJoinLocationResult

    /** 查询失败；[reason] 用于后台日志，不直接展示给玩家。 */
    data class Failed(val reason: String) : IpJoinLocationResult
}
