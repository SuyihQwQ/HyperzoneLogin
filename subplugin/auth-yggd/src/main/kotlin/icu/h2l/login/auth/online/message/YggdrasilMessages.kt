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

package icu.h2l.login.auth.online.message

import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.auth.online.record.YggdrasilFailureReason
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer

object YggdrasilMessages {
    private const val NAMESPACE = "auth-yggd"

    fun authInProgress(player: HyperZonePlayer): Component {
        return render(player, "auth-in-progress")
    }

    fun authSucceeded(player: HyperZonePlayer): Component {
        return render(player, "auth-succeeded")
    }

    fun profileResolveFailed(player: HyperZonePlayer, reason: YggdrasilFailureReason): Component {
        return render(
            player,
            "profile-resolve-failed",
            HyperZoneMessagePlaceholder.component("reason", reasonComponent(player, reason))
        )
    }

    fun verifyCompleteFailed(player: HyperZonePlayer, reason: YggdrasilFailureReason): Component {
        return render(
            player,
            "verify-complete-failed",
            HyperZoneMessagePlaceholder.component("reason", reasonComponent(player, reason))
        )
    }

    fun authFailed(player: HyperZonePlayer, reason: YggdrasilFailureReason): Component {
        return render(
            player,
            "auth-failed",
            HyperZoneMessagePlaceholder.component("reason", reasonComponent(player, reason))
        )
    }

    /**
     * 按玩家 locale 渲染失败原因本身（不带外层模板）。
     */
    fun reasonComponent(player: HyperZonePlayer, reason: YggdrasilFailureReason): Component {
        return render(player, reason.key, *reason.placeholders.toTypedArray())
    }

    /**
     * 渲染失败原因的纯文本摘要，用于事件日志字段（默认 locale）。
     */
    fun reasonText(reason: YggdrasilFailureReason): String {
        val component = HyperZoneMessageServiceProvider.get().render(
            "$NAMESPACE.${reason.key}",
            *reason.placeholders.toTypedArray()
        )
        return PlainTextComponentSerializer.plainText().serialize(component)
    }

    private fun render(
        player: HyperZonePlayer,
        key: String,
        vararg placeholders: HyperZoneMessagePlaceholder
    ): Component {
        return HyperZoneMessageServiceProvider.get().render(player, "$NAMESPACE.$key", *placeholders)
    }
}
