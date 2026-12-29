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

package icu.h2l.login.auth.nide8.record

import icu.h2l.login.auth.nide8.credential.Nide8HyperZoneCredential
import java.util.UUID

/**
 * 认证成功后的凭证准备计划（只读阶段产物，不写库）。
 *
 * [credentialToSubmit] 是计划使用的凭证；真正创建 User / 写入 Entry 绑定
 * 必须由调用方在提交点显式调用 [icu.h2l.login.auth.nide8.service.Nide8CredentialService.commitPreparedAuth]。
 */
data class Nide8CredentialPreparation(
    val credentialToSubmit: Nide8HyperZoneCredential? = null,
    val failureReason: Nide8FailureReason? = null,
    val registrationName: String? = null,
    val createAllowed: Boolean = false,
    val boundUserUUID: UUID? = null,
    val linkGroupBinding: Boolean = false,
)

/**
 * 凭证提交点的显式提交结果。
 */
data class Nide8CredentialCommit(
    val credentialToSubmit: Nide8HyperZoneCredential? = null,
    val failureReason: Nide8FailureReason? = null,
)
