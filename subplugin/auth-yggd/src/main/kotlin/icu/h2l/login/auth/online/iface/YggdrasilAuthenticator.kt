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

package icu.h2l.login.auth.online.iface

import icu.h2l.login.auth.online.record.YggdrasilAuthRequestContext
import icu.h2l.login.auth.online.record.YggdrasilAuthResult

/**
 * Yggdrasil 验证执行入口（两批次验证、并发请求与超时控制）。
 *
 * 抽出接口便于单元测试注入确定性验证结果，生产实现为
 * [icu.h2l.login.auth.online.service.YggdrasilRemoteAuthService]。
 */
fun interface YggdrasilAuthenticator {
    /**
     * 执行一次完整的 Yggdrasil 验证。
     *
     * 第一批次（数据库已命中入口）失败时不再向玩家发送中间提示，避免在多入口场景下
     * 其他入口的失败提示出现在绑定/改名引导之后造成误导；失败详情仅记录到调试日志，
     * 最终结果统一由 [YggdrasilAuthResult] 表达。
     */
    suspend fun authenticate(
        context: YggdrasilAuthRequestContext,
    ): YggdrasilAuthResult
}
