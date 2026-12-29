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

package icu.h2l.api.player

/**
 * 登录方式分类（用于进服广播等弱依赖展示场景）。
 */
enum class HyperZoneLoginMethodKind {
    /** 官方 Yggdrasil（正版）认证。 */
    YGGDRASIL_OFFICIAL,

    /** 第三方皮肤站 Yggdrasil 认证；展示名取入口配置的 `name`。 */
    YGGDRASIL_SKIN_SITE,

    /** 国际版基岩版（Floodgate）认证。 */
    FLOODGATE_INTERNATIONAL,

    /** 网易版基岩版（GeyserNetease 协作标记）认证。 */
    FLOODGATE_NETEASE,

    /** 离线账号认证。 */
    OFFLINE,

    /** MC统一通行证（Nide8Auth，Yggdrasil 协议）认证。 */
    NIDE8,
}

/**
 * 本次登录使用的登录方式描述。
 *
 * @property kind 登录方式分类
 * @property detail 附加展示信息；[HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE] 时
 *   为 Yggdrasil 入口配置的 `name`（不是 `id`），其余场景可为空
 */
data class HyperZoneLoginMethod(
    val kind: HyperZoneLoginMethodKind,
    val detail: String? = null,
)
