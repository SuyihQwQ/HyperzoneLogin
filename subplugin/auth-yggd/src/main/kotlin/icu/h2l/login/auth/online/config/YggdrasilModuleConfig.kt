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

package icu.h2l.login.auth.online.config

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Comment

/**
 * auth-yggd 的模块级配置。
 *
 * 与各 entry 的 `auth-yggd/` 目录配置相互独立。
 */
@ConfigSerializable
class YggdrasilModuleConfig {
    // Yggdrasil 认证链路调试日志
    @Comment("config.yggdrasil.debug")
    var debug: Boolean = false

    // 多入口联动组：组名 -> 入口 ID 列表。
    // 同组入口在 UUID 一致时自动共用同一个 HZL User 绑定。
    @Comment("config.yggdrasil.link-groups")
    var linkGroups: MutableMap<String, MutableList<String>> = mutableMapOf(
        "offical" to mutableListOf("mojang", "littleskin")
    )

    // 第一批次（数据库已命中入口）验证失败时，是否回退到全量并发第二批次。
    @Comment("config.yggdrasil.first-batch-fallback")
    var firstBatchFallback: Boolean = true

    // Yggdrasil 验证总超时时间（毫秒），覆盖两批次与重试的总耗时。
    // 默认 10000ms，低于核心 LoginManager 默认的 12000ms 调度超时。
    @Comment("config.yggdrasil.total-timeout")
    var totalTimeoutMillis: Int = 10_000
}
