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

package icu.h2l.login.floodgate.gn.config

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Comment

@ConfigSerializable
class FloodgateGnConfig {
    // 网易基岩版登录方式的后端尝试列表覆盖
    @Comment("config.floodgate-gn.backend-attempt-list")
    var backendAttemptList: BackendAttemptListConfig = BackendAttemptListConfig()

    @ConfigSerializable
    class BackendAttemptListConfig {
        // 是否启用本登录方式的后端尝试列表覆盖；false 使用 Velocity 原生尝试列表
        @Comment("config.floodgate-gn.backend-attempt-list.enabled")
        var enabled: Boolean = false

        // 按顺序的 Velocity server 名
        @Comment("config.floodgate-gn.backend-attempt-list.servers")
        var servers: MutableList<String> = mutableListOf()
    }
}
