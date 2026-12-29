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

package icu.h2l.login.config

import org.spongepowered.configurate.objectmapping.ConfigSerializable
import org.spongepowered.configurate.objectmapping.meta.Comment

@ConfigSerializable
class ModulesConfig {
    // Floodgate 认证；仅在已安装 floodgate 时生效
    @Comment("config.modules.auth-floodgate")
    val authFloodgate: Boolean = true

    // 离线认证
    @Comment("config.modules.auth-offline")
    val authOffline: Boolean = true

    // Yggdrasil 认证
    @Comment("config.modules.auth-yggd")
    val authYggd: Boolean = true

    // MC统一通行证（Nide8Auth / Yggdrasil 协议）认证
    @Comment("config.modules.auth-nide8")
    val authNide8: Boolean = true

    // 安全防护
    @Comment("config.modules.safe")
    val safe: Boolean = true

    // 皮肤缓存
    @Comment("config.modules.profile-skin")
    val profileSkin: Boolean = true

    // 数据迁移
    @Comment("config.modules.data-merge")
    val dataMerge: Boolean = false

    // CHAT_SESSION_UPDATE 拦截助手
    @Comment("config.modules.helper-chat-session")
    val helperChatSession: Boolean = true

    // 内置 NanoLimbo 后端（支持 1.7～26.4；仅 outpre 模式启用）
    @Suppress("unused")
    @Comment("config.modules.backend-nanolimbo")
    val backendNanolimbo: Boolean = true

    // Raknetify2 客户端 pipeline 兼容（仅在安装 raknetify 时生效）
    @Comment("config.modules.compat-raknet")
    val compatRaknet: Boolean = true

    // 进服 IP 归属地广播（查询 uapis.cn 并向游戏区玩家广播）
    @Comment("config.modules.ipjoin-broadcast")
    val ipjoinBroadcast: Boolean = true

    // Floodgate GeyserNetease 协作（hzl:client-type / hzl:backend-route）
    @Comment("config.modules.floodgate-gn")
    val floodgateGn: Boolean = true
}
