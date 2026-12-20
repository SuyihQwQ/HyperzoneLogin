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

package icu.h2l.login.compat.raknet

import icu.h2l.api.HyperZoneApi
import icu.h2l.api.config.HZLConfig
import icu.h2l.api.log.info
import icu.h2l.api.log.warn
import icu.h2l.api.message.HyperZoneModuleMessageResources
import icu.h2l.api.module.HyperSubModule
import icu.h2l.login.compat.raknet.config.CompatRaknetConfig
import icu.h2l.login.compat.raknet.config.CompatRaknetConfigLoader

/**
 * Raknetify2 兼容模块。
 *
 * 仅通过 [HyperZoneApi.net] 的客户端 channel handler 注册器挂载
 * [RaknetPipelineCompatHandler]；不修改 HZL 的登录状态机，也不要求 Raknetify2 改动。
 * 未安装 Raknetify2 时处理器在每条连接上找不到对应监听器，自动不做任何事。
 */
class CompatRaknetSubModule : HyperSubModule {
    override fun register(api: HyperZoneApi) {
        val dataDirectory = api.dataDirectory
        HyperZoneModuleMessageResources.copyBundledLocales(dataDirectory, NAMESPACE, javaClass.classLoader)

        val settings = RuntimeSettings()
        val access = CompatRaknetConfigLoader.registerAccess(dataDirectory) { loaded ->
            settings.update(loaded)
            applyDeferSetting(api, settings)
        }
        access.reload()

        // 诊断处理器：配置热重载后自动读取最新 enabled/debug 开关。
        api.net.clientChannelHandlers.register(HANDLER_NAME) { _ ->
            RaknetPipelineCompatHandler(
                enabled = { settings.shouldDefer },
                debugEnabled = { settings.debug },
            )
        }
        info {
            "CompatRaknetSubModule 已加载（enabled=${settings.enabled}, " +
                "defer-login-handler=${settings.deferLoginHandler}, debug=${settings.debug}）"
        }
    }

    private fun applyDeferSetting(api: HyperZoneApi, settings: RuntimeSettings) {
        runCatching {
            api.net.clientChannelHandlers.deferLoginHandlerUntilActive(settings.shouldDefer)
        }.onFailure { throwable ->
            warn { "[CompatRaknet] 应用延迟登录处理器配置失败：${throwable.message}" }
        }
    }

    /** 运行期配置快照；由 `/hzl reload` 触发的 [HZLConfig.reload] 更新。 */
    private class RuntimeSettings {
        @Volatile
        var enabled: Boolean = true

        @Volatile
        var deferLoginHandler: Boolean = true

        @Volatile
        var debug: Boolean = false

        val shouldDefer: Boolean
            get() = enabled && deferLoginHandler

        fun update(access: HZLConfig<CompatRaknetConfig>) {
            enabled = (access.get("config.compat-raknet.enabled") as? Boolean) ?: true
            deferLoginHandler = (access.get("config.compat-raknet.defer-login-handler") as? Boolean) ?: true
            debug = (access.get("config.compat-raknet.debug") as? Boolean) ?: false
        }
    }

    companion object {
        const val NAMESPACE: String = "compat-raknet"
        const val HANDLER_NAME: String = "hzl_compat_raknet_pipeline"
    }
}
