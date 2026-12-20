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

package icu.h2l.login.auth.floodgate

import com.velocitypowered.api.command.CommandSource
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import net.kyori.adventure.text.Component

object FloodgateMessages {
    private const val NAMESPACE = "auth-floodgate"

    /**
     * 登录期玩家对象创建失败时的断开提示。
     *
     * 该阶段尚无可用玩家上下文（locale 未知），使用默认 locale 渲染。
     */
    fun initPlayerFailed(): Component {
        return render("init-player-failed")
    }

    fun completeFailed(source: CommandSource?): Component {
        return render(source, "complete-failed")
    }

    fun bindingConflict(source: CommandSource?): Component {
        return render(source, "binding-conflict")
    }

    fun genericDisconnect(source: CommandSource?): Component {
        return render(source, "generic-disconnect")
    }

    private fun render(
        key: String,
        vararg placeholders: HyperZoneMessagePlaceholder
    ): Component {
        return HyperZoneMessageServiceProvider.get().render("$NAMESPACE.$key", *placeholders)
    }

    private fun render(
        source: CommandSource?,
        key: String,
        vararg placeholders: HyperZoneMessagePlaceholder
    ): Component {
        return HyperZoneMessageServiceProvider.get().render(source, "$NAMESPACE.$key", *placeholders)
    }
}
