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

package icu.h2l.login.ipjoin

import com.velocitypowered.api.command.CommandSource
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.player.HyperZoneLoginMethod
import icu.h2l.api.player.HyperZoneLoginMethodKind
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import net.kyori.adventure.text.Component

/**
 * ipjoin-broadcast 玩家消息 helper。
 *
 * 广播按接收者语言逐个渲染；IP 或归属地缺失时使用 `ipjoin-broadcast.unknown` 的本地化文本。
 */
object IpJoinBroadcastMessages {
    private const val NAMESPACE = "ipjoin-broadcast"

    fun broadcast(
        recipient: CommandSource,
        playerName: String,
        ip: String?,
        location: String?,
        loginMethod: HyperZoneLoginMethod?,
        registrationMethod: HyperZoneLoginMethod? = null,
    ): Component {
        val placeholders = arrayOf(
            HyperZoneMessagePlaceholder.text("player", playerName),
            ip?.let { HyperZoneMessagePlaceholder.text("ip", it) }
                ?: HyperZoneMessagePlaceholder.component("ip", unknown(recipient)),
            location?.let { HyperZoneMessagePlaceholder.text("location", it) }
                ?: HyperZoneMessagePlaceholder.component("location", unknown(recipient)),
            HyperZoneMessagePlaceholder.component("login-method", loginMethodLabel(recipient, loginMethod)),
            HyperZoneMessagePlaceholder.component(
                "bound-registration",
                boundRegistration(recipient, registrationMethod),
            ),
        )
        return render(recipient, "broadcast", *placeholders)
    }

    /**
     * 绑定登录时在登录方式后追加“档案注册方式”片段；null 表示非绑定登录，不显示。
     */
    private fun boundRegistration(recipient: CommandSource, registrationMethod: HyperZoneLoginMethod?): Component {
        if (registrationMethod == null) {
            return Component.empty()
        }
        return render(
            recipient,
            "bound-registration",
            HyperZoneMessagePlaceholder.component(
                "profile-registration-method",
                loginMethodLabel(recipient, registrationMethod),
            ),
        )
    }

    /**
     * 按接收者语言渲染登录方式标签。
     *
     * 皮肤站登录展示入口配置的 `name`（由调用方放入 [HyperZoneLoginMethod.detail]）。
     */
    fun loginMethodLabel(recipient: CommandSource, loginMethod: HyperZoneLoginMethod?): Component {
        if (loginMethod == null) {
            return render(recipient, "login-method-unknown")
        }
        return when (loginMethod.kind) {
            HyperZoneLoginMethodKind.YGGDRASIL_OFFICIAL ->
                render(recipient, "login-method-yggdrasil-official")

            HyperZoneLoginMethodKind.YGGDRASIL_SKIN_SITE -> {
                val name = loginMethod.detail?.trim().orEmpty()
                if (name.isEmpty()) {
                    render(recipient, "login-method-unknown")
                } else {
                    render(
                        recipient,
                        "login-method-yggdrasil-skin-site",
                        HyperZoneMessagePlaceholder.text("name", name),
                    )
                }
            }

            HyperZoneLoginMethodKind.FLOODGATE_INTERNATIONAL ->
                render(recipient, "login-method-floodgate-international")

            HyperZoneLoginMethodKind.FLOODGATE_NETEASE ->
                render(recipient, "login-method-floodgate-netease")

            HyperZoneLoginMethodKind.OFFLINE ->
                render(recipient, "login-method-offline")

            HyperZoneLoginMethodKind.NIDE8 ->
                render(recipient, "login-method-nide8")
        }
    }

    private fun unknown(recipient: CommandSource): Component {
        return render(recipient, "unknown")
    }

    private fun render(
        source: CommandSource?,
        key: String,
        vararg placeholders: HyperZoneMessagePlaceholder,
    ): Component {
        return HyperZoneMessageServiceProvider.get().render(source, "$NAMESPACE.$key", *placeholders)
    }
}
