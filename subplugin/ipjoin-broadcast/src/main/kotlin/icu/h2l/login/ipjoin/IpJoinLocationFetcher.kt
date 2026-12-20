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

import com.google.gson.JsonObject

/**
 * IP 归属地 API 响应获取器。
 *
 * 默认实现为 [HttpIpJoinLocationFetcher]（固定请求 uapis.cn）；
 * 抽出接口便于单元测试注入确定性响应。
 */
fun interface IpJoinLocationFetcher {
    /**
     * 按 IP 获取 API 返回的 JSON 对象。
     *
     * @throws java.io.IOException 网络失败、非 2xx、响应非 JSON 对象或 API 返回 `status=fail` 时抛出
     */
    fun fetch(ip: String): JsonObject
}
