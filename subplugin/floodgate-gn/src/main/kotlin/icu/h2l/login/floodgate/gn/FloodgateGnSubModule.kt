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

package icu.h2l.login.floodgate.gn

import icu.h2l.api.HyperZoneApi
import icu.h2l.api.log.info
import icu.h2l.api.message.HyperZoneModuleMessageResources
import icu.h2l.api.module.HyperSubModule
import icu.h2l.api.player.BackendAttemptListOverrideRegistry
import icu.h2l.login.floodgate.gn.config.FloodgateGnConfigLoader

/**
 * Floodgate GeyserNetease（GN）协作模块。
 *
 * 从 auth-floodgate 独立出来的 GN 专属修改：
 * - 注册客户端 channel handler，处理 `hzl:client-type` 与 `hzl:backend-route` 可选负载；
 * - 为网易基岩版设置登录方式覆盖（FLOODGATE_NETEASE）并写入后端尝试列表。
 *
 * 不依赖任何 GeyserNetease 类；无 GN 扩展时本模块静默不产生作用。
 */
class FloodgateGnSubModule : HyperSubModule {
    override fun register(api: HyperZoneApi) {
        HyperZoneModuleMessageResources.copyBundledLocales(api.dataDirectory, "floodgate-gn", javaClass.classLoader)
        FloodgateGnConfigLoader.load(api.dataDirectory)
        BackendAttemptListOverrideRegistry.registerProvider("floodgate-netease") {
            val cfg = FloodgateGnConfigLoader.getConfig().backendAttemptList
            BackendAttemptListOverrideRegistry.Rule(cfg.enabled, cfg.servers)
        }
        api.net.clientChannelHandlers.register(FloodgateGnClientHandler.HANDLER_NAME) { _ ->
            FloodgateGnClientHandler { channel -> api.hyperZonePlayers.getByChannelOrNull(channel) }
        }
        info { "FloodgateGnSubModule 已加载，已注册 hzl:client-type / hzl:backend-route 客户端处理器" }
    }
}
