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

package icu.h2l.login.auth.offline.mail

import icu.h2l.login.auth.offline.config.OfflineAuthConfig
import java.util.Locale

/**
 * 每次投递时读取最新邮箱配置并选择投递方式，使 `auth-offline.toml` 的
 * `main.email.delivery-mode` / `main.email.smtp.*` 修改无需重启即可生效。
 */
class ReloadingOfflineAuthEmailSender(
    private val logger: java.util.logging.Logger,
    private val emailConfigProvider: () -> OfflineAuthConfig.EmailConfig,
) : OfflineAuthEmailSender {
    override fun sendRecoveryCode(
        message: OfflineAuthEmailSender.RecoveryCodeMailMessage
    ): OfflineAuthEmailSender.DeliveryResult {
        val emailConfig = emailConfigProvider()
        val deliveryMode = emailConfig.deliveryMode.uppercase(Locale.ROOT)
        val delegate = when (deliveryMode) {
            "SMTP" -> JakartaMailOfflineAuthEmailSender(
                config = emailConfig.smtp,
                serverName = emailConfig.smtp.serverName,
                logger = logger,
            )

            else -> LoggingOfflineAuthEmailSender(logger, deliveryMode)
        }
        return delegate.sendRecoveryCode(message)
    }
}
