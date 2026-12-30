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

package icu.h2l.login.auth.online.service

import com.google.gson.Gson
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.db.HyperZoneDatabaseManager
import icu.h2l.api.net.HttpClients
import icu.h2l.api.net.ProxySettings
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.online.api.YggdrasilExternalEntryRegistry
import icu.h2l.login.auth.online.config.EntryConfig
import icu.h2l.login.auth.online.config.YggdrasilConfigLoader
import icu.h2l.login.auth.online.config.YggdrasilDebug
import icu.h2l.login.auth.online.config.YggdrasilModuleConfig
import icu.h2l.login.auth.online.db.EntryTableManager
import icu.h2l.login.auth.online.iface.YggdrasilAuthenticator
import icu.h2l.login.auth.online.manager.EntryConfigManager
import icu.h2l.login.auth.online.record.YggdrasilAuthRequestContext
import icu.h2l.login.auth.online.record.YggdrasilAuthResult
import icu.h2l.login.auth.online.record.YggdrasilFailureReason
import icu.h2l.login.auth.online.req.AuthServerConfig
import icu.h2l.login.auth.online.req.AuthenticationRequest
import icu.h2l.login.auth.online.req.AuthenticationRequestEntry
import icu.h2l.login.auth.online.req.AuthenticationResult
import icu.h2l.login.auth.online.req.ConcurrentAuthenticationManager
import icu.h2l.login.auth.online.req.MojangStyleAuthRequest
import icu.h2l.login.auth.online.util.VelocityGson
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.selectAll
import java.net.http.HttpClient
import java.time.Duration
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class YggdrasilRemoteAuthService(
    private val proxy: ProxyServer,
    private val entryConfigManager: EntryConfigManager,
    private val databaseManager: HyperZoneDatabaseManager,
    private val entryTableManager: EntryTableManager,
    private val userService: HyperZoneUserService,
    private val credentialService: YggdrasilCredentialService,
    private val configProvider: () -> YggdrasilModuleConfig = { YggdrasilConfigLoader.getConfig() },
    private val candidateEntryFinder: ((String, UUID) -> List<String>)? = null,
    private val requestFactory: ((EntryConfig, AuthServerConfig) -> AuthenticationRequest)? = null,
) : YggdrasilAuthenticator {
    /**
     * 各 entry 的出网客户端。
     *
     * 代理按 entry 配置，因此不能共用同一个 client；
     * 这里按 entry ID + 连接超时缓存，避免每次认证都重建连接池与线程池。
     */
    private val httpClients = ConcurrentHashMap<String, HttpClient>()

    private companion object {
        /**
         * entry 出网客户端默认连接超时上限（5 秒）；实际取 min(entry timeout, 5s)。
         */
        const val ENTRY_CONNECT_TIMEOUT_MILLIS = 5_000L

        /**
         * 第二阶段外部入口（Nide8）至少预留的预算上限；自带 Yggdrasil 入口失败后
         * 仍有时间尝试外部入口，同时避免自带入口长时间等待导致 Nide8 无预算。
         */
        const val EXTERNAL_ENTRY_RESERVE_MILLIS = 3_000L
    }
    private val gson: Gson = VelocityGson.INSTANCE

    override suspend fun authenticate(
        context: YggdrasilAuthRequestContext
    ): YggdrasilAuthResult {
        val moduleConfig = configProvider()
        val totalTimeoutMillis = moduleConfig.totalTimeoutMillis.coerceAtLeast(1).toLong()
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalTimeoutMillis)

        YggdrasilDebug.log {
            "开始对玩家 ${context.username} (UUID: ${context.uuid}) 进行Yggdrasil验证，总超时=${totalTimeoutMillis}ms，首批回退=${moduleConfig.firstBatchFallback}"
        }

        val finder = candidateEntryFinder ?: ::findCandidateEntriesByClientIdentity
        val knownEntries = finder(context.username, context.uuid)
        if (knownEntries.isNotEmpty()) {
            YggdrasilDebug.log {
                "玩家 ${context.username} 在数据库中找到 ${knownEntries.size} 个Entry记录"
            }

            val firstBatchRequests = buildAuthRequests(knownEntries)
            if (firstBatchRequests.isNotEmpty()) {
                val remaining = remainingMillis(deadlineNanos)
                if (remaining <= 0) {
                    return YggdrasilAuthResult.Timeout
                }
                // 启用回退时给第一批次一半预算，确保第一批次卡住时第二批次仍有机会完成；
                // 禁用回退时第一批次可使用全部剩余预算。
                val firstBatchBudget = if (moduleConfig.firstBatchFallback) {
                    (remaining / 2).coerceAtLeast(1)
                } else {
                    remaining
                }
                val firstBatchResult = executeAuthRequests(
                    context = context,
                    requests = firstBatchRequests,
                    timeoutMillis = firstBatchBudget,
                    batchName = "第一批次"
                )

                if (firstBatchResult is YggdrasilAuthResult.Success) {
                    val validationFailure = validateFirstBatchProfile(context, firstBatchResult)
                    if (validationFailure == null) {
                        return firstBatchResult
                    }
                    if (!moduleConfig.firstBatchFallback) {
                        return validationFailure
                    }
                    YggdrasilDebug.log {
                        "第一批次校验未通过，回退全量验证: user=${context.username}, result=${validationFailure::class.simpleName}"
                    }
                } else {
                    if (!moduleConfig.firstBatchFallback) {
                        return firstBatchResult
                    }
                    YggdrasilDebug.log {
                        "第一批次验证未通过，回退全量验证: user=${context.username}, result=${firstBatchResult::class.simpleName}"
                    }
                }
            }
        }

        val remaining = remainingMillis(deadlineNanos)
        if (remaining <= 0) {
            return YggdrasilAuthResult.Timeout
        }
        YggdrasilDebug.log { "第一批次验证未通过，开始第二批次（所有Yggdrasil Entry），剩余超时=${remaining}ms" }
        return runSecondBatchAuth(context, remaining)
    }

    /**
     * 只读校验第一批次结果：必须命中已绑定的 Entry User 且该 User 存在。
     *
     * @return 校验失败结果；null 表示通过
     */
    private fun validateFirstBatchProfile(
        context: YggdrasilAuthRequestContext,
        result: YggdrasilAuthResult
    ): YggdrasilAuthResult? {
        val success = result as? YggdrasilAuthResult.Success ?: return null
        val entryProfileId = credentialService.findBoundProfileIdByAuthenticatedEntry(success)
            ?: return YggdrasilAuthResult.Failed(YggdrasilFailureReason.FirstBatchNotBound)

        if (userService.getUser(entryProfileId) == null) {
            return YggdrasilAuthResult.Failed(YggdrasilFailureReason.FirstBatchUserMissing)
        }

        YggdrasilDebug.log {
            "[YggdrasilFlow] 第一批次已确认可信 User: user=${context.username} requestUuid=${context.uuid} authenticatedName=${success.profile.name} authenticatedUuid=${success.profile.id} pid=$entryProfileId"
        }
        return null
    }

    private suspend fun runSecondBatchAuth(
        context: YggdrasilAuthRequestContext,
        timeoutMillis: Long
    ): YggdrasilAuthResult {
        val allConfigs = entryConfigManager.getAllConfigs().values.toList()
        if (allConfigs.isEmpty()) {
            return YggdrasilAuthResult.NoEntriesConfigured
        }

        // 外部 Yggdrasil 兼容入口（如 auth-nide8）依赖 auth-yggd 的认证编排，
        // 但尝试顺序必须排在自带 Yggdrasil 入口之后：自带入口全部失败/未命中时才进入外部阶段。
        val builtInConfigs = allConfigs.filterNot { YggdrasilExternalEntryRegistry.isExternal(it.id) }
        val externalConfigs = allConfigs.filter { YggdrasilExternalEntryRegistry.isExternal(it.id) }
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis.coerceAtLeast(1))

        if (builtInConfigs.isNotEmpty()) {
            val builtInBudget = if (externalConfigs.isEmpty()) {
                timeoutMillis.coerceAtLeast(1)
            } else {
                val reserve = (timeoutMillis / 3).coerceIn(1L, EXTERNAL_ENTRY_RESERVE_MILLIS)
                (timeoutMillis - reserve).coerceAtLeast(1)
            }
            val builtInResult = executeAuthRequests(
                context = context,
                requests = buildAuthRequests(builtInConfigs),
                timeoutMillis = builtInBudget,
                batchName = "第二批次(Yggdrasil)"
            )
            if (builtInResult is YggdrasilAuthResult.Success || externalConfigs.isEmpty()) {
                return builtInResult
            }
            val remaining = remainingMillis(deadlineNanos)
            if (remaining <= 0) {
                return builtInResult
            }
            return executeAuthRequests(
                context = context,
                requests = buildAuthRequests(externalConfigs),
                timeoutMillis = remaining,
                batchName = "第二批次(Nide8)"
            )
        }

        return executeAuthRequests(
            context = context,
            requests = buildAuthRequests(externalConfigs),
            timeoutMillis = remainingMillis(deadlineNanos).coerceAtLeast(1),
            batchName = "第二批次(Nide8)"
        )
    }

    private fun findCandidateEntriesByClientIdentity(username: String, uuid: UUID): List<String> {
        val foundEntries = mutableSetOf<String>()
        val allEntries = entryConfigManager.getAllConfigs()

        databaseManager.executeTransaction {
            for ((_, entryConfig) in allEntries) {
                val entryTable = entryTableManager.getEntryTable(entryConfig.id.lowercase()) ?: continue
                val hasRecord = entryTable.selectAll()
                    .where { (entryTable.name eq username) or (entryTable.uuid eq uuid) }
                    .count() > 0
                if (hasRecord) {
                    foundEntries.add(entryConfig.id)
                    YggdrasilDebug.log {
                        "在Entry表 ${entryConfig.id} 中找到玩家 $username 的记录"
                    }
                }
            }
        }

        return foundEntries.toList()
    }

    private fun buildAuthRequests(entries: List<Any>): List<Pair<String, AuthenticationRequest>> {
        val requests = mutableListOf<Pair<String, AuthenticationRequest>>()
        for (entry in entries) {
            val entryConfig = when (entry) {
                is String -> entryConfigManager.getConfigById(entry)
                is EntryConfig -> entryConfigManager.getConfigById(entry.id) ?: entry
                else -> null
            } ?: continue

            val timeoutMs = entryConfig.yggdrasil.timeout.coerceAtLeast(1).toLong()
            val retry = entryConfig.yggdrasil.retry.coerceAtLeast(0)
            val retryDelayMs = entryConfig.yggdrasil.retryDelay.coerceAtLeast(0).toLong()
            val authServerConfig = AuthServerConfig(
                url = entryConfig.yggdrasil.url,
                name = entryConfig.name,
                connectTimeout = Duration.ofMillis(timeoutMs.coerceAtMost(ENTRY_CONNECT_TIMEOUT_MILLIS)),
                readTimeout = Duration.ofMillis(timeoutMs),
                retry = retry,
                retryDelay = Duration.ofMillis(retryDelayMs),
            )
            val authRequest = requestFactory?.invoke(entryConfig, authServerConfig)
                ?: MojangStyleAuthRequest(
                    config = authServerConfig,
                    httpClient = resolveHttpClient(entryConfig, authServerConfig.connectTimeout.toMillis()),
                    gson = gson,
                    preventProxy = proxy.configuration.shouldPreventClientProxyConnections()
                )
            requests += entryConfig.id to authRequest
        }

        return requests
    }

    /**
     * 取该 entry 对应的 HttpClient，首次使用时按 entry 的代理配置构建。
     */
    private fun resolveHttpClient(entryConfig: EntryConfig, connectTimeoutMillis: Long): HttpClient {
        val cacheKey = "${entryConfig.id}:$connectTimeoutMillis"
        return httpClients.computeIfAbsent(cacheKey) {
            val entryProxy = entryConfig.yggdrasil.proxy
            YggdrasilDebug.log {
                "[YggdrasilFlow] 为 entry 准备 HTTP 客户端: entry=${entryConfig.id}, proxyType=${entryProxy.type}, proxy=${entryProxy.hostname}:${entryProxy.port}"
            }
            HttpClients.withProxy(
                settings = ProxySettings(
                    type = entryProxy.type,
                    hostname = entryProxy.hostname,
                    port = entryProxy.port,
                    username = entryProxy.username,
                    password = entryProxy.password
                ),
                connectTimeoutMillis = connectTimeoutMillis
            )
        }
    }

    private suspend fun executeAuthRequests(
        context: YggdrasilAuthRequestContext,
        requests: List<Pair<String, AuthenticationRequest>>,
        timeoutMillis: Long,
        batchName: String
    ): YggdrasilAuthResult {
        YggdrasilDebug.log { "$batchName: 开始并发验证，共 ${requests.size} 个 Entry，超时=${timeoutMillis}ms" }

        val authManager = ConcurrentAuthenticationManager(
            authRequests = requests.map { AuthenticationRequestEntry(it.first, it.second) },
            globalTimeout = Duration.ofMillis(timeoutMillis.coerceAtLeast(1))
        )

        return when (val result = authManager.authenticate(context.username, context.serverId, context.playerIp)) {
            is AuthenticationResult.Success -> YggdrasilAuthResult.Success(
                profile = result.profile,
                entryId = result.entryId ?: "unknown",
                serverUrl = result.serverUrl
            )
            is AuthenticationResult.Failure -> YggdrasilAuthResult.Failed(
                reason = result.reason,
                statusCode = result.statusCode
            )
            is AuthenticationResult.Timeout -> YggdrasilAuthResult.Timeout
        }
    }

    private fun remainingMillis(deadlineNanos: Long): Long {
        return TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
    }
}
