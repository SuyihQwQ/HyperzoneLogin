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

package icu.h2l.login.auth.online.record

import icu.h2l.api.event.auth.AuthenticationFailureEvent
import icu.h2l.api.message.HyperZoneMessagePlaceholder

/**
 * Yggdrasil 验证失败原因。
 *
 * 所有面向玩家的失败文案都必须通过 [key] 从 i18n 资源渲染，
 * 禁止在代码里拼接硬编码的玩家可见文本。
 *
 * @property key 相对于 `auth-yggd` 命名空间的消息 key
 * @property eventReason 发布 [AuthenticationFailureEvent] 时使用的失败分类
 * @property placeholders 渲染该原因时使用的占位符
 * @property diagnosticDetail 仅用于日志/事件摘要的技术细节，不直接面向玩家
 */
sealed class YggdrasilFailureReason(
    val key: String,
    val eventReason: AuthenticationFailureEvent.Reason,
    val placeholders: List<HyperZoneMessagePlaceholder> = emptyList(),
    val diagnosticDetail: String? = null,
) {
    fun debugSummary(): String {
        val detail = diagnosticDetail?.trim()
        return if (detail.isNullOrEmpty()) key else "$key: $detail"
    }

    /** 没有配置任何 Yggdrasil Entry。 */
    data object NoEntries : YggdrasilFailureReason(
        key = "reason.no-entries",
        eventReason = AuthenticationFailureEvent.Reason.NO_PROVIDERS,
    )

    /** 全部 Entry 或单次验证超时。 */
    data object Timeout : YggdrasilFailureReason(
        key = "reason.timeout",
        eventReason = AuthenticationFailureEvent.Reason.TIMEOUT,
    )

    /** 单次 HTTP 请求失败（网络异常等）。 */
    data class RequestFailed(val detail: String?) : YggdrasilFailureReason(
        key = "reason.request-failed",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
        placeholders = listOf(HyperZoneMessagePlaceholder.text("detail", detail.orEmpty())),
        diagnosticDetail = detail,
    )

    /** 认证服务器返回 200 但响应体无法解析。 */
    data class ResponseParseFailed(val detail: String?) : YggdrasilFailureReason(
        key = "reason.response-parse-failed",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
        placeholders = listOf(HyperZoneMessagePlaceholder.text("detail", detail.orEmpty())),
        diagnosticDetail = detail,
    )

    /** 认证服务器返回 204：离线账号尝试登录在线模式。 */
    data object NotPremium : YggdrasilFailureReason(
        key = "reason.not-premium",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
    )

    /** 认证服务器返回了预期之外的状态码。 */
    data class UnexpectedStatus(val status: Int) : YggdrasilFailureReason(
        key = "reason.unexpected-status",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
        placeholders = listOf(HyperZoneMessagePlaceholder.text("status", status)),
        diagnosticDetail = "HTTP $status",
    )

    /** 单个 Entry 请求抛出异常。 */
    data class EntryException(val entryId: String, val detail: String?) : YggdrasilFailureReason(
        key = "reason.entry-exception",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
        placeholders = listOf(
            HyperZoneMessagePlaceholder.text("entry", entryId),
            HyperZoneMessagePlaceholder.text("detail", detail.orEmpty()),
        ),
        diagnosticDetail = "$entryId: ${detail.orEmpty()}",
    )

    /** 全部 Entry 均失败。 */
    data class AllEntriesFailed(val count: Int, val details: String) : YggdrasilFailureReason(
        key = "reason.all-entries-failed",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
        placeholders = listOf(
            HyperZoneMessagePlaceholder.text("count", count),
            HyperZoneMessagePlaceholder.text("details", details),
        ),
        diagnosticDetail = details,
    )

    /** 第一批次认证成功但未命中已绑定的 Entry User。 */
    data object FirstBatchNotBound : YggdrasilFailureReason(
        key = "reason.first-batch-not-bound",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
    )

    /** 第一批次认证成功但绑定的 User 已不存在。 */
    data object FirstBatchUserMissing : YggdrasilFailureReason(
        key = "reason.first-batch-user-missing",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
    )

    /** 已绑定的 Entry 记录指向不存在的 HZL User。 */
    data object BoundUserMissing : YggdrasilFailureReason(
        key = "reason.bound-user-missing",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
    )

    /** 可信认证通过，但当前注册名/UUID 无法创建档案（名称或 UUID 冲突）。 */
    data object CreateBlocked : YggdrasilFailureReason(
        key = "reason.create-blocked",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
    )

    /** 创建 HZL User 失败。 */
    data class UserCreateFailed(val detail: String?) : YggdrasilFailureReason(
        key = "reason.user-create-failed",
        eventReason = AuthenticationFailureEvent.Reason.UNKNOWN,
        placeholders = listOf(HyperZoneMessagePlaceholder.text("detail", detail.orEmpty())),
        diagnosticDetail = detail,
    )

    /** 写入 Entry 绑定失败。 */
    data class EntryBindFailed(val detail: String?) : YggdrasilFailureReason(
        key = "reason.entry-bind-failed",
        eventReason = AuthenticationFailureEvent.Reason.UNKNOWN,
        placeholders = listOf(HyperZoneMessagePlaceholder.text("detail", detail.orEmpty())),
        diagnosticDetail = detail,
    )

    /** Entry 绑定与现有记录冲突。 */
    data class EntryBindConflict(val detail: String?) : YggdrasilFailureReason(
        key = "reason.entry-bind-conflict",
        eventReason = AuthenticationFailureEvent.Reason.REMOTE_REJECTED,
        placeholders = listOf(HyperZoneMessagePlaceholder.text("detail", detail.orEmpty())),
        diagnosticDetail = detail,
    )

    /** 异步验证任务抛出未预期异常。 */
    data class AuthTaskFailed(val detail: String?) : YggdrasilFailureReason(
        key = "reason.auth-task-failed",
        eventReason = AuthenticationFailureEvent.Reason.UNKNOWN,
        placeholders = listOf(HyperZoneMessagePlaceholder.text("detail", detail.orEmpty())),
        diagnosticDetail = detail,
    )

    /** 验证结果尚未就绪。 */
    data object VerificationNotReady : YggdrasilFailureReason(
        key = "reason.verification-not-ready",
        eventReason = AuthenticationFailureEvent.Reason.UNKNOWN,
    )

    /** 流程被清理/取消。 */
    data object AuthFlowCleared : YggdrasilFailureReason(
        key = "reason.auth-flow-cleared",
        eventReason = AuthenticationFailureEvent.Reason.UNKNOWN,
    )
}
