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

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.log.info
import icu.h2l.api.message.HyperZoneModuleMessageResources
import icu.h2l.api.module.HyperSubModule
import icu.h2l.login.ipjoin.config.IpJoinBroadcastConfigLoader
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.logging.Logger

/**
 * 进服 IP 归属地广播模块（ipjoin-broadcast）接入点。
 *
 * 模块由核心按 `core.toml` 的 `modules.ipjoin-broadcast` 加载（内置/独立插件均适用）。
 * 监听游戏区进入事件，异步查询 IP 归属地并向游戏区玩家广播；查询失败按本地化“未知”广播。
 */
class IpJoinBroadcastSubModule : HyperSubModule {
    override fun register(api: HyperZoneApi) {
        val dataDirectory = api.dataDirectory
        val logger = Logger.getLogger(LOGGER_NAME)
        HyperZoneModuleMessageResources.copyBundledLocales(dataDirectory, NAMESPACE, javaClass.classLoader)

        val locationService = IpJoinLocationService(
            configProvider = { IpJoinBroadcastConfigLoader.getConfig() },
            fetcher = HttpIpJoinLocationFetcher(),
        )
        IpJoinBroadcastConfigLoader.registerAccess(dataDirectory) { loaded ->
            locationService.clearCache()
            loaded.validationError()?.let { error ->
                logger.warning("ipjoin-broadcast 配置无效，进服广播将跳过：$error")
            }
        }
        IpJoinBroadcastConfigLoader.getConfig().validationError()?.let { error ->
            logger.warning("ipjoin-broadcast 配置无效，进服广播将跳过：$error")
        }

        val lookupExecutor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "hzl-ipjoin-lookup").apply { isDaemon = true }
        }
        val listener = IpJoinBroadcastListener(
            api = api,
            locationService = locationService,
            configProvider = { IpJoinBroadcastConfigLoader.getConfig() },
            executor = lookupExecutor,
            logger = logger,
        )
        api.proxy.eventManager.register(api, listener)
        api.proxy.eventManager.register(api, object {
            @Subscribe
            fun onShutdown(@Suppress("UNUSED_PARAMETER") event: ProxyShutdownEvent) {
                shutdownExecutor(lookupExecutor)
            }
        })

        info {
            "IpJoinBroadcastSubModule 已加载（缓存 TTL=${IpJoinBroadcastConfigLoader.getConfig().cache.ttlSeconds}s）"
        }
    }

    private fun shutdownExecutor(executor: ExecutorService) {
        executor.shutdownNow()
    }

    companion object {
        const val NAMESPACE: String = "ipjoin-broadcast"
        private const val LOGGER_NAME: String = "hzl-ipjoin-broadcast"
    }
}
