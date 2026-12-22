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
 */

package icu.h2l.api.util

import java.util.*

/**
 * Java 服务端（Paper 1.20.5+ / 1.21.11 等）对玩家档案名的合法性校验。
 *
 * 基岩版 / 网易玩家名可能包含中文、空格或其他非 ASCII 字符；Paper 的
 * `CraftPlayerProfile.createAuthLibProfile` 只接受 `[A-Za-z0-9_]{1,16}`，
 * 否则会在后端登录阶段直接抛 `IllegalArgumentException`。
 *
 * 本工具把不合法名称稳定地转换为合法 ASCII 名：
 * - 保留原名称中的 ASCII 字母、数字、下划线；
 * - 追加 6 位种子后缀（优先使用 UUID 末尾 6 位十六进制，与 GeyserNetease 算法一致），避免中文名折叠后撞名；
 * - 结果始终满足 `^[A-Za-z0-9_]{1,16}$`。
 */
object JavaNameUtils {
    private val VALID_NAME = Regex("^[A-Za-z0-9_]{1,16}$")

    fun isValid(name: String?): Boolean {
        return name != null && VALID_NAME.matches(name)
    }

    /**
     * 将任意名称转为 Java 合法玩家名；已经合法的名称原样返回。
     *
     * @param name 原始名称
     * @param seed 用于生成稳定后缀的种子；推荐传玩家 UUID，保证与 GeyserNetease 的
     *             `NetEaseNames.sanitizeJavaName(name, neteaseUid)` 生成相同结果。
     */
    fun sanitize(name: String?, seed: Any? = null): String {
        if (isValid(name)) return name!!
        val raw = name.orEmpty()
        var cleaned = raw.map { ch ->
            if ((ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') || ch == '_') ch else '_'
        }.joinToString("").replace(Regex("_+"), "_").trim('_')

        val suffix = seedSuffix(seed)
        val maxBaseLength = (16 - suffix.length - 1).coerceAtLeast(1)
        if (cleaned.length > maxBaseLength) {
            cleaned = cleaned.substring(0, maxBaseLength).trimEnd('_')
        }
        if (cleaned.isEmpty()) cleaned = "NE"
        return (cleaned + "_" + suffix).take(16)
    }

    private fun seedSuffix(seed: Any?): String {
        val raw = when (seed) {
            null -> ""
            is UUID -> seed.toString().replace("-", "")
            is Long -> java.lang.Long.toUnsignedString(seed, 16)
            else -> seed.toString().replace("-", "")
        }
        val hex = raw.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }.lowercase(Locale.ROOT)
        return hex.takeLast(6).ifEmpty { "0" }
    }
}
