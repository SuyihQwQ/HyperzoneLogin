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

package icu.h2l.login.merge

import com.velocitypowered.api.command.CommandSource
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.message.HyperZoneMessageService
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import icu.h2l.api.player.HyperZonePlayer
import net.kyori.adventure.text.Component

internal class RecordingMessageService : HyperZoneMessageService {
    data class RenderCall(val key: String, val placeholders: Map<String, String>)

    val calls = mutableListOf<RenderCall>()

    fun bind() {
        HyperZoneMessageServiceProvider.bind(this)
    }

    override fun reload() = Unit

    override fun render(key: String, vararg placeholders: HyperZoneMessagePlaceholder): Component {
        return record(key, placeholders)
    }

    override fun render(
        source: CommandSource?,
        key: String,
        vararg placeholders: HyperZoneMessagePlaceholder
    ): Component {
        return record(key, placeholders)
    }

    override fun render(
        player: HyperZonePlayer,
        key: String,
        vararg placeholders: HyperZoneMessagePlaceholder
    ): Component {
        return record(key, placeholders)
    }

    private fun record(key: String, placeholders: Array<out HyperZoneMessagePlaceholder>): Component {
        val values = placeholders.associate { placeholder ->
            val value = when (placeholder) {
                is HyperZoneMessagePlaceholder.Text -> placeholder.value
                is HyperZoneMessagePlaceholder.ComponentValue -> placeholder.value.toString()
            }
            placeholder.name to value
        }
        calls += RenderCall(key, values)
        return Component.text(key)
    }
}
