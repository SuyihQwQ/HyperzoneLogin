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

package icu.h2l.login.backend.nanolimbo

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import icu.h2l.api.HyperZoneApi
import icu.h2l.api.log.info
import icu.h2l.api.log.warn
import icu.h2l.api.message.HyperZoneModuleMessageResources
import icu.h2l.api.module.HyperSubModule
import icu.h2l.login.backend.nanolimbo.command.NanoLimboCommand
import ua.nanit.limbo.server.HyperZoneLimboServer
import java.nio.file.Files
import java.nio.file.Path

class NanoLimboSubModule : HyperSubModule {
    @Volatile
    private var limboServer: HyperZoneLimboServer? = null

    override fun register(api: HyperZoneApi) {
        val dataDirectory = api.dataDirectory.resolve("backend-nanolimbo")
        Files.createDirectories(dataDirectory)

        HyperZoneModuleMessageResources.copyBundledLocales(api.dataDirectory, "backend-nanolimbo", javaClass.classLoader)
        writeForwardingSecret(api, dataDirectory)

        val server = HyperZoneLimboServer(dataDirectory)
        server.forwardingModeOverride = resolveVelocityForwardingMode(api)
        server.forwardingSecretForOverride = resolveForwardingSecret(api)
        limboServer = server

        api.proxy.eventManager.register(api, object {
            @Subscribe
            fun onShutdown(@Suppress("UNUSED_PARAMETER") event: ProxyShutdownEvent) {
                runCatching { limboServer?.stop() }
                    .onFailure { throwable -> warn { "backend-nanolimbo 停止失败: ${throwable.message}" } }
            }
        })

        val startupThread = Thread {
            runCatching { server.start() }
                .onSuccess {
                    info { "backend-nanolimbo 已在 ${server.boundAddress()} 启动 (NanoLimbo ${server.limboVersion()})" }
                }
                .onFailure { throwable -> warn { "backend-nanolimbo 启动失败: ${throwable.message}" } }
        }
        startupThread.name = "backend-nanolimbo-startup"
        startupThread.isDaemon = true
        startupThread.start()

        registerCommand(api, server)

        info { "backend-nanolimbo 已加载，NanoLimbo 后端正在 ${dataDirectory.toAbsolutePath()} 启动" }
    }

    /**
     * 把 Velocity 的 modern forwarding secret 同步到 NanoLimbo 数据目录。
     *
     * 默认 settings.yml 使用 `secret: '@forwarding.secret'`，NanoLimbo 会相对自身数据目录读取该文件，
     * 因此内嵌模式下无需用户手工维护转发密钥。
     */
    private fun writeForwardingSecret(api: HyperZoneApi, dataDirectory: Path) {
        val secretBytes = resolveForwardingSecret(api)
        if (secretBytes == null || secretBytes.isEmpty()) {
            warn { "无法读取 Velocity forwarding secret，backend-nanolimbo 的 MODERN forwarding 可能无法通过校验" }
        }
        runCatching {
            Files.write(dataDirectory.resolve("forwarding.secret"), secretBytes ?: ByteArray(0))
        }.onFailure { throwable ->
            warn { "backend-nanolimbo 写入 forwarding.secret 失败: ${throwable.message}" }
        }
    }

    private fun resolveVelocityForwardingMode(api: HyperZoneApi): String? {
        val configuration = api.proxy.configuration
        return runCatching {
            configuration.javaClass.methods
                .firstOrNull { it.name == "getPlayerInfoForwardingMode" && it.parameterCount == 0 }
                ?.invoke(configuration)
                ?.toString()
        }.getOrNull()
    }

    private fun resolveForwardingSecret(api: HyperZoneApi): ByteArray? {
        // Velocity API 的 ProxyConfig 不暴露 forwarding secret，运行时实现类 VelocityConfiguration 才有；
        // 先反射读取内部 getter，再回退到 Velocity 工作目录的 forwarding.secret 文件。
        val configuration = api.proxy.configuration
        val fromConfiguration = runCatching {
            configuration.javaClass.methods
                .firstOrNull { it.name == "getForwardingSecret" && it.parameterCount == 0 }
                ?.invoke(configuration) as? ByteArray
        }.getOrNull()
        if (fromConfiguration != null && fromConfiguration.isNotEmpty()) {
            return fromConfiguration
        }

        val secretFile = Path.of("forwarding.secret")
        return runCatching {
            if (Files.isRegularFile(secretFile)) Files.readAllBytes(secretFile) else null
        }.getOrNull()
    }

    private fun registerCommand(api: HyperZoneApi, server: HyperZoneLimboServer) {
        val command = NanoLimboCommand(server).createCommand()
        val meta = api.proxy.commandManager.metaBuilder(command)
            .aliases(COMMAND_ALIAS)
            .build()
        api.proxy.commandManager.register(meta, command)
        info { "backend-nanolimbo 管理命令 /$COMMAND_NAME 与 /$COMMAND_ALIAS 已注册" }
    }

    companion object {
        private const val COMMAND_NAME = "hzl-limbo"
        private const val COMMAND_ALIAS = "hzllimbo"
    }
}
