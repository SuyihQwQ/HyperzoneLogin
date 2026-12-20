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

package icu.h2l.login.safe.service

import com.velocitypowered.api.command.CommandSource
import icu.h2l.login.safe.SafeMessages
import icu.h2l.login.safe.config.SafeConfig
import icu.h2l.login.safe.config.UsernameSettings
import net.kyori.adventure.text.Component

class UsernameValidator(
    private val settings: () -> UsernameSettings,
) {
    constructor(config: SafeConfig.UsernameConfig) : this({
        UsernameSettings(
            enable = config.enable,
            minLength = config.minLength,
            maxLength = config.maxLength,
            denyLeadingOrTrailingWhitespace = config.denyLeadingOrTrailingWhitespace,
            pattern = config.pattern,
        )
    })

    private val lock = Any()
    private var cachedPattern: String? = null
    private var cachedRegex: Regex? = null

    fun validate(username: String, source: CommandSource? = null): Component? {
        val current = settings()
        if (!current.enable) {
            return null
        }
        if (username.length !in current.minLength..current.maxLength) {
            return SafeMessages.usernameLengthInvalid(source)
        }
        if (current.denyLeadingOrTrailingWhitespace && username != username.trim()) {
            return SafeMessages.usernameWhitespaceInvalid(source)
        }
        if (!regexFor(current.pattern).matches(username)) {
            return SafeMessages.usernamePatternInvalid(source)
        }
        return null
    }

    private fun regexFor(pattern: String): Regex {
        synchronized(lock) {
            if (cachedPattern == pattern) {
                cachedRegex?.let { return it }
            }
            val compiled = Regex(pattern)
            cachedPattern = pattern
            cachedRegex = compiled
            return compiled
        }
    }
}
