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

package icu.h2l.login.auth.floodgate.config

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Comment

@ConfigSerializable
class FloodgateAuthConfig {
    // 去除 Floodgate 玩家名前缀
    @Comment("config.floodgate.strip-prefix")
    var stripUsernamePrefix: Boolean = true

    // 透传 Floodgate UUID
    @Comment("config.floodgate.pass-uuid")
    var passFloodgateUuidToProfileResolve: Boolean = true

    // Floodgate UUID 与已有任意渠道游戏内 UUID 一致时自动绑定
    @Comment("config.floodgate.auto-bind-linked-uuid")
    var autoBindLinkedUuid: Boolean = true

    // 模块调试日志
    @Comment("config.floodgate.debug")
    var debug: Boolean = false

    // 国际基岩版登录方式的后端尝试列表覆盖
    @Comment("config.floodgate.backend-attempt-list")
    var backendAttemptList: BackendAttemptListConfig = BackendAttemptListConfig()

    @ConfigSerializable
    class BackendAttemptListConfig {
        // 是否启用本登录方式的后端尝试列表覆盖；false 使用 Velocity 原生尝试列表
        @Comment("config.floodgate.backend-attempt-list.enabled")
        var enabled: Boolean = false

        // 按顺序的 Velocity server 名
        @Comment("config.floodgate.backend-attempt-list.servers")
        var servers: MutableList<String> = mutableListOf()
    }
}
