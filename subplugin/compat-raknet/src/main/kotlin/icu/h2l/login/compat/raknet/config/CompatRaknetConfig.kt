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

package icu.h2l.login.compat.raknet.config

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Comment

/**
 * compat-raknet 模块配置。
 */
@ConfigSerializable
class CompatRaknetConfig {
    // 是否启用 Raknetify2 兼容处理；false 时完全不调整客户端登录 pipeline 顺序
    @Comment("config.compat-raknet.enabled")
    var enabled: Boolean = true

    // 是否延迟插入 HZL 登录处理器，使其位于 Raknetify2 监听器之后
    @Comment("config.compat-raknet.defer-login-handler")
    var deferLoginHandler: Boolean = true

    // 是否输出 pipeline 顺序检查等兼容处理调试日志
    @Comment("config.compat-raknet.debug")
    var debug: Boolean = false
}
