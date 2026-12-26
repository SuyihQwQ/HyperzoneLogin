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

package icu.h2l.api.profile

import icu.h2l.api.db.InGameProfile
import icu.h2l.api.db.User
import icu.h2l.api.player.HyperZoneLoginMethod
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 历史档案（没有记录注册登录方式）的注册方式推断结果。
 */
data class ProfileRegistrationMethodResolution(
    val loginMethod: HyperZoneLoginMethod,
    val attemptListKey: String? = null,
)

/**
 * 历史档案注册登录方式解析器。
 *
 * 新注册档案会直接写入注册方式；只有旧版本留下的空记录会按优先级调用这些解析器。
 * 解析器应只读查询模块自己的绑定表，不得再次调用 User 服务。
 */
fun interface ProfileRegistrationMethodResolver {
    fun resolve(user: User, activeInGameProfile: InGameProfile?): ProfileRegistrationMethodResolution?
}

/**
 * 历史档案注册方式解析器注册表（按注册顺序优先）。
 */
object ProfileRegistrationMethodResolverRegistry {
    private data class Entry(
        val priority: Int,
        val resolver: ProfileRegistrationMethodResolver,
    )

    private val resolvers = CopyOnWriteArrayList<Entry>()

    fun register(priority: Int = 0, resolver: ProfileRegistrationMethodResolver) {
        resolvers.add(Entry(priority, resolver))
    }

    fun clear() {
        resolvers.clear()
    }

    fun resolve(user: User, activeInGameProfile: InGameProfile?): ProfileRegistrationMethodResolution? {
        for (entry in resolvers.sortedByDescending { it.priority }) {
            val result = runCatching { entry.resolver.resolve(user, activeInGameProfile) }.getOrNull()
            if (result != null) return result
        }
        return null
    }
}
