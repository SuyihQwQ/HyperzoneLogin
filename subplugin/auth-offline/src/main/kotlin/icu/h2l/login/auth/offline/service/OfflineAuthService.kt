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

package icu.h2l.login.auth.offline.service

import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import icu.h2l.api.event.auth.AuthenticationFailureEvent
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.player.HyperZonePlayerAccessor
import icu.h2l.api.profile.HyperZoneCredentialFlowProvider
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.auth.offline.OfflineAuthMessages
import icu.h2l.login.auth.offline.api.db.OfflineAuthEntry
import icu.h2l.login.auth.offline.config.AuthOfflineConfigLoader
import icu.h2l.login.auth.offline.db.OfflineAuthRepository
import icu.h2l.login.auth.offline.mail.OfflineAuthEmailSender
import icu.h2l.login.auth.offline.totp.OfflineTotpAuthenticator
import net.kyori.adventure.text.Component
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.*
import java.util.concurrent.ConcurrentHashMap

class OfflineAuthService(
    private val repository: OfflineAuthRepository,
    private val pendingRegistrations: PendingOfflineRegistrationManager,
    private val playerAccessor: HyperZonePlayerAccessor,
    private val userService: HyperZoneUserService,
    private val emailSender: OfflineAuthEmailSender,
    private val totpAuthenticator: OfflineTotpAuthenticator,
    private val proxy: ProxyServer
) {
    data class Result(val success: Boolean, val message: Component)
    data class SessionCheckResult(val passed: Boolean, val message: Component? = null)
    data class SessionPrepareResult(
        val passed: Boolean,
        val message: Component? = null,
        val credential: OfflineHyperZoneCredential? = null,
    )

    /**
     * 待绑定离线注册的补全结果。
     *
     * - [handled] = false：当前会话不存在待绑定离线凭证，调用方应继续走其他认证路径；
     * - [handled] = true 且 [passed] = true：已用待绑定凭证完成建档/绑定/attach；
     * - [handled] = true 且 [passed] = false：[message] 说明失败原因与下一步指引。
     */
    data class PendingRegistrationResult(
        val handled: Boolean,
        val passed: Boolean,
        val message: Component? = null,
    )

    private enum class UnavailableReason {
        NO_SESSION_CONTEXT,
        ATTACHED_WITHOUT_OFFLINE_ENTRY,
        AMBIGUOUS_CONTEXT,
    }

    private sealed interface EntryLookup {
        data class Found(val entry: OfflineAuthEntry) : EntryLookup
        data class Unavailable(val reason: UnavailableReason) : EntryLookup
    }

    private val logger = java.util.logging.Logger.getLogger("hzl-auth-offline")
    private val secureRandom = SecureRandom()

    /**
     * 当前连接发起的邮箱找回目标（连接名 → offline_auth.user_uuid）。
     *
     * `/email recovery <email>` 仅凭邮箱定位账号，因此后续 `/email code` 与
     * `/email setpassword` 必须沿用该目标，不能要求连接名与离线账号名一致。
     */
    private val recoveryTargetByPlayer = ConcurrentHashMap<String, UUID>()

    /**
     * 待绑定注册的补全锁，防止并发 dispatch 对同一玩家重复建档。
     */
    private val pendingCompletionLock = Any()

    fun register(player: Player, password: String): Result {
        val hyperZonePlayer = playerAccessor.getByPlayer(player)

        val username = hyperZonePlayer.getSubmittedCredentials().filterIsInstance<OfflineHyperZoneCredential>()
            .firstOrNull()?.getRegistrationName() ?: player.username
        val normalizedName = username.lowercase(Locale.ROOT)
        if (repository.getByName(normalizedName) != null) {
            return Result(false, OfflineAuthMessages.OFFLINE_PASSWORD_ALREADY_SET)
        }

        validatePassword(username, password)?.let {
            return it
        }

        val attachedUser = userService.getAttachedUser(hyperZonePlayer)
        if (attachedUser != null) {
            return bindExistingProfile(player, hyperZonePlayer, attachedUser, username, normalizedName, password)
        }

        // 使用凭证探针与 ProfileService 交互，避免裸露传递注册名与 UUID
        val probeCredential = offlineCredential(normalizedName = normalizedName, registrationName = username)
        if (userService.canCreateUser(probeCredential)) {
            val profile = try {
                userService.createUser(probeCredential)
            } catch (throwable: IllegalStateException) {
                return Result(false, componentFromThrowable(throwable, OfflineAuthMessages.REGISTER_FAILED))
            }

            return createOfflinePasswordEntry(
                player = player,
                hyperZonePlayer = hyperZonePlayer,
                normalizedName = normalizedName,
                password = password,
                userUUID = profile.id,
                successMessage = OfflineAuthMessages.REGISTER_SUCCESS,
                failureMessage = OfflineAuthMessages.REGISTER_FAILED,
                markVerified = true,
                issueSession = AuthOfflineConfigLoader.getConfig().main.session.enabled &&
                    AuthOfflineConfigLoader.getConfig().main.session.issueOnRegister
            )
        }

        val pendingCredential = createPendingOfflineCredential(
            hyperZonePlayer = hyperZonePlayer,
            registrationName = username,
            normalizedName = normalizedName,
            password = password
        )
        val submitted = runCatching {
            submitOrReplaceOfflineCredential(hyperZonePlayer, pendingCredential)
        }
        if (submitted.isFailure) {
            pendingCredential.pendingRegistrationIdOrNull()?.let(pendingRegistrations::remove)
            return Result(
                false,
                componentFromThrowable(submitted.exceptionOrNull()!!, OfflineAuthMessages.REGISTER_BIND_PENDING_ERROR)
            )
        }
        val verified = runCatching {
            HyperZoneCredentialFlowProvider.get().overVerify(hyperZonePlayer)
        }
        if (verified.isFailure) {
            pendingCredential.pendingRegistrationIdOrNull()?.let(pendingRegistrations::remove)
            return Result(
                false,
                componentFromThrowable(verified.exceptionOrNull()!!, OfflineAuthMessages.REGISTER_BIND_PENDING_ERROR)
            )
        }

        return Result(true, OfflineAuthMessages.REGISTER_BIND_PENDING)
    }

    private fun bindExistingProfile(
        player: Player,
        hyperZonePlayer: HyperZonePlayer,
        profile: icu.h2l.api.db.User,
        username: String,
        normalizedName: String,
        password: String
    ): Result {
        if (!hyperZonePlayer.canBind()) {
            return Result(false, OfflineAuthMessages.REGISTER_BIND_DENIED)
        }
        if (repository.getByProfileId(profile.id) != null || repository.getByName(normalizedName) != null) {
            return Result(false, OfflineAuthMessages.OFFLINE_PASSWORD_ALREADY_SET)
        }

        validatePassword(username, password)?.let {
            return it
        }

        return createOfflinePasswordEntry(
            player = player,
            hyperZonePlayer = hyperZonePlayer,
            normalizedName = normalizedName,
            password = password,
            userUUID = profile.id,
            successMessage = OfflineAuthMessages.REGISTER_BOUND_SUCCESS,
            failureMessage = OfflineAuthMessages.REGISTER_FAILED
        )
    }

    private fun createOfflinePasswordEntry(
        player: Player,
        hyperZonePlayer: HyperZonePlayer,
        normalizedName: String,
        password: String,
        userUUID: UUID,
        successMessage: Component,
        failureMessage: Component,
        markVerified: Boolean = false,
        issueSession: Boolean = false
    ): Result {
        val created = repository.create(
            name = normalizedName,
            passwordHash = hashPassword(password),
            hashFormat = HASH_FORMAT_SHA256,
            userUUID = userUUID
        )
        return if (created) {
            if (markVerified) {
                val submitted = runCatching {
                    submitOrReplaceOfflineCredential(
                        hyperZonePlayer,
                        offlineCredential(normalizedName, userUUID = userUUID)
                    )
                }
                if (submitted.isFailure) {
                    return Result(
                        false,
                        componentFromThrowable(
                            submitted.exceptionOrNull()!!,
                            OfflineAuthMessages.PROFILE_ATTACH_FAILED_AFTER_LOGIN
                        )
                    )
                }
                val verified = runCatching {
                    HyperZoneCredentialFlowProvider.get().overVerify(hyperZonePlayer)
                }
                if (verified.isFailure) {
                    return Result(
                        false,
                        componentFromThrowable(
                            verified.exceptionOrNull()!!,
                            OfflineAuthMessages.PROFILE_ATTACH_FAILED_AFTER_LOGIN
                        )
                    )
                }
            }
            if (issueSession) {
                issueSession(userUUID, player)
            }
            Result(true, successMessage)
        } else {
            Result(false, failureMessage)
        }
    }

    fun login(player: Player, password: String, totpCode: String? = null): Result {
        return loginInternal(player, null, password, totpCode)
    }

    fun loginAs(player: Player, username: String, password: String, totpCode: String? = null): Result {
        return loginInternal(player, username, password, totpCode)
    }

    private fun loginInternal(player: Player, username: String?, password: String, totpCode: String? = null): Result {
        val hyperPlayer = playerAccessor.getByPlayer(player)
        if (hyperPlayer.hasAttachedUser()) {
            return Result(false, OfflineAuthMessages.ALREADY_LOGGED_IN)
        }

        val entry = resolveLoginEntry(player, username)
            ?: return Result(false, missingLoginEntryMessage(player.username, username))

        val now = System.currentTimeMillis()
        val blockedUntil = entry.loginBlockedUntil
        if (blockedUntil != null && blockedUntil > now) {
            publishAuthFailure(
                player = player,
                authType = AuthenticationFailureEvent.AuthType.OFFLINE,
                reason = AuthenticationFailureEvent.Reason.RATE_LIMITED,
                reasonMessage = OfflineAuthMessages.FAILURE_LOGIN_BLOCKED
            )
            return Result(false, OfflineAuthMessages.loginBlocked(((blockedUntil - now) / 1000).coerceAtLeast(1)))
        }

        if (!verifyPassword(password, entry)) {
            val protection = AuthOfflineConfigLoader.getConfig().main.login
            val nextFailCount = entry.loginFailCount + 1
            if (nextFailCount >= protection.maxAttempts) {
                val blockedTo = now + protection.blockSeconds * 1000L
                repository.updateLoginProtection(entry.userUUID, 0, blockedTo)
                publishAuthFailure(
                    player = player,
                    authType = AuthenticationFailureEvent.AuthType.OFFLINE,
                    reason = AuthenticationFailureEvent.Reason.RATE_LIMITED,
                    reasonMessage = OfflineAuthMessages.FAILURE_LOGIN_BLOCKED_AFTER_FAILURES
                )
                return Result(false, OfflineAuthMessages.loginBlocked(protection.blockSeconds.toLong()))
            }

            repository.updateLoginProtection(entry.userUUID, nextFailCount, null)
            val remainingAttempts = (protection.maxAttempts - nextFailCount).coerceAtLeast(0)
            publishAuthFailure(
                player = player,
                authType = AuthenticationFailureEvent.AuthType.OFFLINE,
                reason = AuthenticationFailureEvent.Reason.INVALID_CREDENTIALS,
                reasonMessage = OfflineAuthMessages.FAILURE_PASSWORD_MISMATCH
            )
            return Result(false, OfflineAuthMessages.wrongPasswordWithRemainingAttempts(remainingAttempts))
        }

        repository.resetLoginProtection(entry.userUUID)

        if (isTotpEnabled(entry)) {
            val trimmedCode = totpCode?.trim().orEmpty()
            if (trimmedCode.isEmpty()) {
                publishAuthFailure(
                    player = player,
                    authType = AuthenticationFailureEvent.AuthType.OFFLINE,
                    reason = AuthenticationFailureEvent.Reason.TOTP_REQUIRED,
                    reasonMessage = OfflineAuthMessages.FAILURE_TOTP_REQUIRED
                )
                return Result(false, OfflineAuthMessages.TOTP_LOGIN_REQUIRED)
            }
            if (!totpAuthenticator.verifyCode(entry.name, entry.totpSecret!!, trimmedCode)) {
                publishAuthFailure(
                    player = player,
                    authType = AuthenticationFailureEvent.AuthType.OFFLINE,
                    reason = AuthenticationFailureEvent.Reason.TOTP_INVALID,
                    reasonMessage = OfflineAuthMessages.FAILURE_TOTP_INVALID
                )
                return Result(false, OfflineAuthMessages.TOTP_INVALID_CODE)
            }
        }

        val submitted = runCatching {
            submitOrReplaceOfflineCredential(
                hyperPlayer,
                offlineCredential(entry.name, userUUID = entry.userUUID)
            )
        }
        if (submitted.isFailure) {
            return Result(
                false,
                componentFromThrowable(submitted.exceptionOrNull()!!, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
            )
        }
        val verified = runCatching {
            HyperZoneCredentialFlowProvider.get().overVerify(hyperPlayer)
        }
        if (verified.isFailure) {
            return Result(
                false,
                componentFromThrowable(verified.exceptionOrNull()!!, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
            )
        }
        issueSession(entry.userUUID, player)
        return Result(true, OfflineAuthMessages.LOGIN_SUCCESS)
    }

    fun beginTotpSetup(player: Player, password: String): Result {
        ensureTotpFeatureEnabled()?.let { return it }

        return withEntry(player) { entry ->
            val userUUID = entry.userUUID
            if (!verifyPassword(password, entry)) {
                return@withEntry Result(false, OfflineAuthMessages.PASSWORD_WRONG)
            }
            if (isTotpEnabled(entry)) {
                return@withEntry Result(false, OfflineAuthMessages.TOTP_ALREADY_ENABLED)
            }

            val setup = totpAuthenticator.createSetup(userUUID, entry.name)
            Result(true, OfflineAuthMessages.totpSetupGenerated(setup.secret, setup.otpAuthUrl))
        }
    }

    fun confirmTotpSetup(player: Player, code: String): Result {
        ensureTotpFeatureEnabled()?.let { return it }

        return withEntry(player) { entry ->
            val userUUID = entry.userUUID
            if (isTotpEnabled(entry)) {
                return@withEntry Result(false, OfflineAuthMessages.TOTP_ALREADY_ENABLED)
            }

            val pendingSetup = totpAuthenticator.getPendingSetup(userUUID)
                ?: return@withEntry Result(false, OfflineAuthMessages.TOTP_PENDING_NOT_FOUND)
            if (!totpAuthenticator.verifyPendingCode(userUUID, entry.name, code)) {
                return@withEntry Result(false, OfflineAuthMessages.TOTP_INVALID_CODE)
            }

            if (repository.updateTotpSecret(userUUID, pendingSetup.secret)) {
                totpAuthenticator.clearPendingSetup(userUUID)
                repository.clearSession(userUUID)
                Result(true, OfflineAuthMessages.TOTP_ENABLED)
            } else {
                Result(false, OfflineAuthMessages.TOTP_ENABLE_FAILED)
            }
        }
    }

    fun disableTotp(player: Player, password: String, code: String): Result {
        ensureTotpFeatureEnabled()?.let { return it }

        return withEntry(player) { entry ->
            val userUUID = entry.userUUID
            if (!verifyPassword(password, entry)) {
                return@withEntry Result(false, OfflineAuthMessages.PASSWORD_WRONG)
            }
            val secret = entry.totpSecret ?: return@withEntry Result(false, OfflineAuthMessages.TOTP_NOT_ENABLED)
            if (!totpAuthenticator.verifyCode(entry.name, secret, code)) {
                return@withEntry Result(false, OfflineAuthMessages.TOTP_INVALID_CODE)
            }

            if (repository.updateTotpSecret(userUUID, null)) {
                totpAuthenticator.clearPendingSetup(userUUID)
                Result(true, OfflineAuthMessages.TOTP_DISABLED)
            } else {
                Result(false, OfflineAuthMessages.TOTP_DISABLE_FAILED)
            }
        }
    }

    fun changePassword(player: Player, oldPassword: String, newPassword: String): Result {
        return withEntry(player) { entry ->
            val userUUID = entry.userUUID
            if (!verifyPassword(oldPassword, entry)) {
                return@withEntry Result(false, OfflineAuthMessages.OLD_PASSWORD_WRONG)
            }

            validatePassword(entry.name, newPassword)?.let {
                return@withEntry it
            }

            val updated = repository.updatePassword(
                userUUID = userUUID,
                passwordHash = hashPassword(newPassword),
                hashFormat = HASH_FORMAT_SHA256
            )
            if (updated) {
                Result(true, OfflineAuthMessages.PASSWORD_CHANGED)
            } else {
                Result(false, OfflineAuthMessages.PASSWORD_UPDATE_FAILED)
            }
        }
    }

    /**
     * 真正登出当前会话：
     * 1. 清理当前账号的离线 short session；
     * 2. 调用核心 [HyperZonePlayer.resetVerify] 清除凭证、用户缓存与会话临时状态；
     * 3. 断开连接，确保玩家重新进入时处于全新等待区会话，可以再次 `/login`。
     */
    fun logout(player: Player): Result {
        val hyperPlayer = playerAccessor.getByPlayer(player)
        if (!hyperPlayer.hasAttachedUser()) {
            return Result(false, OfflineAuthMessages.NOT_LOGGED_IN)
        }

        val attachedUserUUID = userService.getAttachedUser(hyperPlayer)?.id
            ?: hyperPlayer.getSubmittedCredentials().firstOrNull()?.getBoundUserUUID()
        if (attachedUserUUID != null) {
            repository.clearSession(attachedUserUUID)
        }
        clearRecoveryTarget(player)
        hyperPlayer.resetVerify()

        val disconnectMessage = OfflineAuthMessages.LOGOUT_SUCCESS
        player.sendMessage(disconnectMessage)
        player.disconnect(disconnectMessage)
        return Result(true, disconnectMessage)
    }

    fun unregister(player: Player, password: String): Result {
        return withEntry(player) { entry ->
            val userUUID = entry.userUUID
            if (!verifyPassword(password, entry)) {
                return@withEntry Result(false, OfflineAuthMessages.PASSWORD_WRONG)
            }

            val deleted = repository.deleteByProfileId(userUUID)
            if (deleted) {
                clearRecoveryTarget(player)
                Result(true, OfflineAuthMessages.UNREGISTER_SUCCESS)
            } else {
                Result(false, OfflineAuthMessages.UNREGISTER_FAILED)
            }
        }
    }

    fun addEmail(player: Player, password: String, email: String, confirmEmail: String): Result {
        ensureEmailFeatureEnabled()?.let { return it }

        if (!email.equals(confirmEmail, ignoreCase = true)) {
            return Result(false, OfflineAuthMessages.EMAIL_MISMATCH)
        }

        val normalizedEmail = normalizeEmail(email) ?: return Result(false, OfflineAuthMessages.EMAIL_INVALID)
        return withEntry(player) { entry ->
            val userUUID = entry.userUUID
            if (!verifyPassword(password, entry)) {
                return@withEntry Result(false, OfflineAuthMessages.PASSWORD_WRONG)
            }

            val occupied = repository.getByEmail(normalizedEmail)
            if (occupied != null && occupied.userUUID != userUUID) {
                return@withEntry Result(false, OfflineAuthMessages.EMAIL_ALREADY_USED)
            }

            if (repository.updateEmail(userUUID, normalizedEmail)) {
                Result(true, OfflineAuthMessages.EMAIL_ADDED)
            } else {
                Result(false, OfflineAuthMessages.EMAIL_BIND_FAILED)
            }
        }
    }

    fun changeEmail(player: Player, password: String, oldEmail: String, newEmail: String): Result {
        ensureEmailFeatureEnabled()?.let { return it }

        val normalizedOldEmail = normalizeEmail(oldEmail) ?: return Result(false, OfflineAuthMessages.EMAIL_INVALID)
        val normalizedNewEmail = normalizeEmail(newEmail) ?: return Result(false, OfflineAuthMessages.EMAIL_INVALID)
        return withEntry(player) { entry ->
            val userUUID = entry.userUUID
            if (!verifyPassword(password, entry)) {
                return@withEntry Result(false, OfflineAuthMessages.PASSWORD_WRONG)
            }

            if (!normalizedOldEmail.equals(entry.email, ignoreCase = true)) {
                return@withEntry Result(false, OfflineAuthMessages.EMAIL_OLD_MISMATCH)
            }

            val occupied = repository.getByEmail(normalizedNewEmail)
            if (occupied != null && occupied.userUUID != userUUID) {
                return@withEntry Result(false, OfflineAuthMessages.EMAIL_ALREADY_USED)
            }

            if (repository.updateEmail(userUUID, normalizedNewEmail)) {
                Result(true, OfflineAuthMessages.EMAIL_CHANGED)
            } else {
                Result(false, OfflineAuthMessages.EMAIL_CHANGE_FAILED)
            }
        }
    }

    fun showEmail(player: Player, password: String): Result {
        ensureEmailFeatureEnabled()?.let { return it }

        return withEntry(player) { entry ->
            if (!verifyPassword(password, entry)) {
                return@withEntry Result(false, OfflineAuthMessages.PASSWORD_WRONG)
            }

            if (entry.email.isNullOrBlank()) {
                Result(false, OfflineAuthMessages.EMAIL_NOT_SET)
            } else {
                Result(true, OfflineAuthMessages.emailShow(entry.email))
            }
        }
    }

    fun startEmailRecovery(player: Player, email: String): Result {
        ensureEmailFeatureEnabled()?.let { return it }

        val normalizedEmail = normalizeEmail(email) ?: return Result(false, OfflineAuthMessages.EMAIL_INVALID)
        val entry = repository.getByEmail(normalizedEmail) ?: return Result(false, OfflineAuthMessages.EMAIL_NOT_SET)
        val userUUID = entry.userUUID
        val now = System.currentTimeMillis()
        val emailConfig = AuthOfflineConfigLoader.getConfig().main.email
        val cooldownMillis = emailConfig.recoveryCooldownSeconds * 1000L

        if (entry.recoveryRequestedAt != null && now - entry.recoveryRequestedAt < cooldownMillis) {
            val remaining = ((cooldownMillis - (now - entry.recoveryRequestedAt)) / 1000).coerceAtLeast(1)
            return Result(false, OfflineAuthMessages.recoveryCooldown(remaining))
        }

        val code = generateRecoveryCode(emailConfig.recoveryCodeLength)
        val expireAt = now + emailConfig.recoveryCodeExpireMinutes * 60_000L
        if (!repository.startRecovery(userUUID, hashPassword(code), expireAt, now)) {
            return Result(false, OfflineAuthMessages.RECOVERY_CODE_WRITE_FAILED)
        }

        val deliveryResult = deliverRecoveryCode(entry.name, normalizedEmail, code, expireAt)
        if (!deliveryResult.success) {
            repository.clearRecoveryState(userUUID)
            clearRecoveryTarget(player)
            return Result(false, OfflineAuthMessages.recoverySendFailure(deliveryResult.diagnosticMessage))
        }

        recoveryTargetByPlayer[playerKey(player)] = userUUID
        val successMessage = if (!deliveryResult.diagnosticMessage.isNullOrBlank() &&
            !deliveryResult.diagnosticMessage.equals("SMTP", ignoreCase = true)
        ) {
            OfflineAuthMessages.recoveryEmailSentWithDiagnostic(deliveryResult.diagnosticMessage)
        } else {
            OfflineAuthMessages.RECOVERY_EMAIL_SENT
        }
        return Result(true, successMessage)
    }

    fun verifyRecoveryCode(player: Player, code: String): Result {
        ensureEmailFeatureEnabled()?.let { return it }

        val entry = resolveRecoveryEntry(player) ?: return Result(false, OfflineAuthMessages.EMAIL_RECOVERY_NOT_STARTED)
        val userUUID = entry.userUUID
        val storedHash = entry.recoveryCodeHash ?: return Result(false, OfflineAuthMessages.RECOVERY_CODE_NOT_REQUESTED)
        val now = System.currentTimeMillis()

        if (entry.recoveryCodeExpireAt == null || entry.recoveryCodeExpireAt < now) {
            repository.clearRecoveryState(userUUID)
            clearRecoveryTarget(player)
            return Result(false, OfflineAuthMessages.RECOVERY_CODE_EXPIRED)
        }

        val emailConfig = AuthOfflineConfigLoader.getConfig().main.email
        if (entry.recoveryVerifyTries >= emailConfig.maxCodeVerifyAttempts) {
            repository.clearRecoveryState(userUUID)
            clearRecoveryTarget(player)
            return Result(false, OfflineAuthMessages.recoveryCodeAttemptsExceeded())
        }

        if (hashPassword(code) != storedHash) {
            repository.incrementRecoveryVerifyTries(userUUID)
            return Result(false, OfflineAuthMessages.RECOVERY_CODE_INCORRECT)
        }

        val verifiedUntil = now + emailConfig.resetPasswordWindowMinutes * 60_000L
        return if (repository.markRecoveryVerified(userUUID, verifiedUntil)) {
            Result(true, OfflineAuthMessages.RECOVERY_CODE_CORRECT)
        } else {
            Result(false, OfflineAuthMessages.RECOVERY_STATE_UPDATE_FAILED)
        }
    }

    fun setPasswordByRecovery(player: Player, newPassword: String): Result {
        ensureEmailFeatureEnabled()?.let { return it }

        val hyperPlayer = playerAccessor.getByPlayer(player)
        val entry = resolveRecoveryEntry(player) ?: return Result(false, OfflineAuthMessages.EMAIL_RECOVERY_NOT_STARTED)
        val userUUID = entry.userUUID
        val verifiedUntil = entry.resetPasswordVerifiedUntil
        val now = System.currentTimeMillis()
        if (verifiedUntil == null || verifiedUntil < now) {
            repository.clearRecoveryState(userUUID)
            clearRecoveryTarget(player)
            return Result(false, OfflineAuthMessages.RECOVERY_PASSWORD_WINDOW_EXPIRED)
        }

        validatePassword(entry.name, newPassword)?.let {
            return it
        }

        val updated = repository.updatePassword(userUUID, hashPassword(newPassword), HASH_FORMAT_SHA256)
        if (!updated) {
            return Result(false, OfflineAuthMessages.PASSWORD_RESET_FAILED)
        }

        clearRecoveryTarget(player)
        if (hyperPlayer.hasAttachedUser()) {
            return Result(true, OfflineAuthMessages.PASSWORD_CHANGED)
        }

        val submitted = runCatching {
            submitOrReplaceOfflineCredential(
                hyperPlayer,
                offlineCredential(entry.name, userUUID = userUUID)
            )
        }
        if (submitted.isFailure) {
            return Result(
                false,
                componentFromThrowable(submitted.exceptionOrNull()!!, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
            )
        }
        val verified = runCatching {
            HyperZoneCredentialFlowProvider.get().overVerify(hyperPlayer)
        }
        if (verified.isFailure) {
            return Result(
                false,
                componentFromThrowable(verified.exceptionOrNull()!!, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
            )
        }
        issueSession(userUUID, player)
        return Result(true, OfflineAuthMessages.PASSWORD_CHANGE_AUTO_AUTHED)
    }

    fun getJoinPrompts(player: Player): List<Component> {
        val hyperPlayer = playerAccessor.getByPlayer(player)
        if (hyperPlayer.hasAttachedUser()) {
            return emptyList()
        }

        val submittedOfflineCredentials = hyperPlayer.getSubmittedCredentials()
            .filterIsInstance<OfflineHyperZoneCredential>()
        if (submittedOfflineCredentials.any { it.pendingRegistrationIdOrNull() != null && it.getBoundUserUUID() == null }) {
            return listOf(OfflineAuthMessages.PENDING_BIND_PROMPT)
        }

        val entry = when (val lookup = lookupEntryByPlayer(player)) {
            is EntryLookup.Found -> lookup.entry
            is EntryLookup.Unavailable -> if (lookup.reason == UnavailableReason.NO_SESSION_CONTEXT) {
                // 提示仅用于展示“该连接名是否已注册”；不会据此执行任何账号操作。
                resolveLoginTargetEntry(player)
            } else {
                null
            }
        }
        val prompts = ArrayList<Component>()

        if (entry == null) {
            prompts += OfflineAuthMessages.REGISTER_REQUEST
            prompts += OfflineAuthMessages.LOGIN_OTHER_USERNAME_PROMPT
            return prompts
        }

        prompts += OfflineAuthMessages.LOGIN_REQUEST
        if (isTotpEnabled(entry)) {
            prompts += OfflineAuthMessages.TOTP_LOGIN_HINT
        }
        prompts += OfflineAuthMessages.CHANGE_PASSWORD_PROMPT
        if (AuthOfflineConfigLoader.getConfig().main.prompt.showRecoveryHint && !entry.email.isNullOrBlank()) {
            prompts += OfflineAuthMessages.RECOVERY_HINT
        }
        if (AuthOfflineConfigLoader.getConfig().main.email.enabled) {
            prompts += if (entry.email.isNullOrBlank()) {
                OfflineAuthMessages.EMAIL_ADD_PROMPT
            } else {
                OfflineAuthMessages.emailShow(entry.email)
            }
        }
        if (AuthOfflineConfigLoader.getConfig().main.totp.enabled) {
            prompts += if (isTotpEnabled(entry)) {
                OfflineAuthMessages.TOTP_REMOVE_PROMPT
            } else {
                OfflineAuthMessages.TOTP_ADD_PROMPT
            }
        }
        return prompts
    }

    fun tryAutoLoginPrepare(player: Player): SessionPrepareResult? {
        val sessionConfig = AuthOfflineConfigLoader.getConfig().main.session
        if (!sessionConfig.enabled) {
            return null
        }

        val hyperPlayer = playerAccessor.getByPlayer(player)
        if (hyperPlayer.hasAttachedUser()) {
            return SessionPrepareResult(true)
        }

        val entry = resolveSessionEntry(player, hyperPlayer) ?: return null
        val userUUID = entry.userUUID
        if (isTotpEnabled(entry) && !AuthOfflineConfigLoader.getConfig().main.totp.allowSessionBypass) {
            repository.clearSession(userUUID)
            publishAuthFailure(
                player = player,
                authType = AuthenticationFailureEvent.AuthType.OFFLINE,
                reason = AuthenticationFailureEvent.Reason.SESSION_REJECTED,
                reasonMessage = OfflineAuthMessages.FAILURE_SESSION_BYPASS_TOTP
            )
            return SessionPrepareResult(false, OfflineAuthMessages.TOTP_LOGIN_REQUIRED)
        }
        val sessionIssuedAt = entry.sessionIssuedAt ?: return null
        val sessionExpiresAt = entry.sessionExpiresAt ?: return null
        val currentIp = getPlayerRemoteAddress(player)
        val now = System.currentTimeMillis()

        val invalidByTime = sessionExpiresAt <= now || sessionIssuedAt > sessionExpiresAt
        val invalidByIp = sessionConfig.bindIp && entry.sessionIp != currentIp
        if (invalidByTime || invalidByIp) {
            repository.clearSession(userUUID)
            publishAuthFailure(
                player = player,
                authType = AuthenticationFailureEvent.AuthType.OFFLINE,
                reason = AuthenticationFailureEvent.Reason.SESSION_REJECTED,
                reasonMessage = if (invalidByIp) {
                    OfflineAuthMessages.FAILURE_SESSION_IP_MISMATCH
                } else {
                    OfflineAuthMessages.FAILURE_SESSION_EXPIRED
                }
            )
            return SessionPrepareResult(false, OfflineAuthMessages.SESSION_INVALID)
        }

        return SessionPrepareResult(
            passed = true,
            message = OfflineAuthMessages.SESSION_AUTO_LOGIN,
            credential = offlineCredential(entry.name, userUUID = userUUID),
        )
    }

    fun tryAutoLogin(player: Player): SessionCheckResult? {
        val prepared = tryAutoLoginPrepare(player) ?: return null
        if (!prepared.passed) {
            return SessionCheckResult(false, prepared.message)
        }
        val hyperPlayer = playerAccessor.getByPlayer(player)
        val credential = prepared.credential
            ?: return SessionCheckResult(false, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
        val submitted = runCatching {
            submitOrReplaceOfflineCredential(hyperPlayer, credential)
        }
        if (submitted.isFailure) {
            return SessionCheckResult(
                false,
                componentFromThrowable(submitted.exceptionOrNull()!!, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
            )
        }
        val verified = runCatching {
            HyperZoneCredentialFlowProvider.get().overVerify(hyperPlayer)
        }
        if (verified.isFailure) {
            return SessionCheckResult(
                false,
                componentFromThrowable(verified.exceptionOrNull()!!, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
            )
        }
        return SessionCheckResult(true, prepared.message)
    }

    /**
     * 完成当前会话中“待绑定离线注册”的建档/绑定/attach。
     *
     * 供 `/rename` 替换凭证后的等待区认证重试（`LoginHandleRequestEvent` claim）使用：
     * - 只读取当前会话已提交的待绑定离线凭证，绝不按连接名或数据库同名记录猜测目标；
     * - 使用凭证当前 registrationName（已由 `withRegistrationName` 更新）建档；
     * - 在锁内二次检查是否已 attach / 已绑定 / 名称是否被占用，避免重复建档；
     * - 无法完成时返回明确的下一步提示。
     */
    fun completePendingRegistration(player: Player): PendingRegistrationResult {
        val hyperPlayer = playerAccessor.getByPlayer(player)
        if (hyperPlayer.hasAttachedUser()) {
            return PendingRegistrationResult(handled = true, passed = true)
        }

        val pendingCredentials = hyperPlayer.getSubmittedCredentials()
            .filterIsInstance<OfflineHyperZoneCredential>()
            .filter { it.pendingRegistrationIdOrNull() != null }
        if (pendingCredentials.isEmpty()) {
            return PendingRegistrationResult(handled = false, passed = false)
        }
        if (pendingCredentials.size > 1) {
            return PendingRegistrationResult(
                handled = true,
                passed = false,
                message = OfflineAuthMessages.ACCOUNT_CONTEXT_AMBIGUOUS
            )
        }

        return synchronized(pendingCompletionLock) {
            completePendingRegistrationLocked(hyperPlayer)
        }
    }

    private fun completePendingRegistrationLocked(hyperPlayer: HyperZonePlayer): PendingRegistrationResult {
        if (hyperPlayer.hasAttachedUser()) {
            return PendingRegistrationResult(handled = true, passed = true)
        }

        val currentPending = hyperPlayer.getSubmittedCredentials()
            .filterIsInstance<OfflineHyperZoneCredential>()
            .filter { it.pendingRegistrationIdOrNull() != null }
        if (currentPending.isEmpty()) {
            return PendingRegistrationResult(handled = false, passed = false)
        }
        if (currentPending.size > 1) {
            return PendingRegistrationResult(
                handled = true,
                passed = false,
                message = OfflineAuthMessages.ACCOUNT_CONTEXT_AMBIGUOUS
            )
        }

        val pendingCredential = currentPending.single()
        val pendingId = pendingCredential.pendingRegistrationIdOrNull()
            ?: return PendingRegistrationResult(true, false, OfflineAuthMessages.REGISTER_PENDING_MISSING)

        if (pendingCredential.getBoundUserUUID() != null) {
            // 上一次尝试已经完成绑定但尚未 attach：只重试 overVerify，不重复建档。
            return attachAndVerify(hyperPlayer)
        }

        val pending = pendingRegistrations.get(pendingId)
            ?: return PendingRegistrationResult(true, false, OfflineAuthMessages.REGISTER_PENDING_MISSING)
        val normalizedName = pending.normalizedName
        if (repository.getByName(normalizedName) != null) {
            return PendingRegistrationResult(true, false, OfflineAuthMessages.REGISTER_PENDING_NAME_TAKEN)
        }
        if (!userService.canCreateUser(pendingCredential)) {
            return PendingRegistrationResult(true, false, OfflineAuthMessages.REGISTER_PENDING_CREATE_BLOCKED)
        }

        val createdUser = try {
            userService.createUser(pendingCredential)
        } catch (throwable: Throwable) {
            return PendingRegistrationResult(
                true,
                false,
                componentFromThrowable(throwable, OfflineAuthMessages.REGISTER_FAILED)
            )
        }
        val bound = runCatching {
            userService.bindSubmittedCredentials(hyperPlayer, createdUser.id)
        }
        if (bound.isFailure) {
            logger.warning(
                "待绑定离线注册完成绑定失败: userUUID=${createdUser.id} name=$normalizedName reason=${bound.exceptionOrNull()?.message}"
            )
            return PendingRegistrationResult(
                true,
                false,
                componentFromThrowable(bound.exceptionOrNull()!!, OfflineAuthMessages.REGISTER_FAILED)
            )
        }
        return attachAndVerify(hyperPlayer)
    }

    private fun attachAndVerify(hyperPlayer: HyperZonePlayer): PendingRegistrationResult {
        val verified = runCatching {
            HyperZoneCredentialFlowProvider.get().overVerify(hyperPlayer)
        }
        if (verified.isFailure) {
            return PendingRegistrationResult(
                true,
                false,
                componentFromThrowable(verified.exceptionOrNull()!!, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
            )
        }
        return if (hyperPlayer.hasAttachedUser()) {
            PendingRegistrationResult(true, true, OfflineAuthMessages.REGISTER_SUCCESS)
        } else {
            PendingRegistrationResult(true, false, OfflineAuthMessages.ATTACHED_PROFILE_MISSING)
        }
    }

    private fun verifyPassword(password: String, entry: OfflineAuthEntry): Boolean {
        return when (entry.hashFormat.lowercase(Locale.ROOT)) {
            HASH_FORMAT_PLAIN -> password == entry.passwordHash
            HASH_FORMAT_SHA256 -> hashPassword(password) == entry.passwordHash
            HASH_FORMAT_AUTHME -> verifyAuthMe(password, entry.passwordHash)
            else -> hashPassword(password) == entry.passwordHash
        }
    }

    private fun hashPassword(password: String): String {
        return sha256Hex(password)
    }

    private fun verifyAuthMe(password: String, storedHash: String): Boolean {
        val parts = storedHash.split("$")
        if (parts.size != 4) {
            return false
        }

        val salt = parts[2]
        val expected = parts[3]
        val first = hashPassword(password)
        val computed = sha256Hex(first + salt)
        return computed.equals(expected, ignoreCase = true)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(input.toByteArray(StandardCharsets.UTF_8))
        return bytes.joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun validatePassword(username: String, password: String): Result? {
        val policy = AuthOfflineConfigLoader.getConfig().main.password
        if (password.length !in policy.minLength..policy.maxLength) {
            return Result(false, OfflineAuthMessages.unsafePassword(policy.minLength, policy.maxLength))
        }

        if (policy.denyNameInPassword && password.lowercase(Locale.ROOT).contains(username.lowercase(Locale.ROOT))) {
            return Result(false, OfflineAuthMessages.passwordContainsName(username))
        }

        return null
    }

    private fun resolveLoginEntry(player: Player, explicitUsername: String?): OfflineAuthEntry? {
        val normalizedExplicitName = explicitUsername
            ?.trim()
            ?.takeUnless { it.isEmpty() }
            ?.lowercase(Locale.ROOT)
        if (normalizedExplicitName != null) {
            return repository.getByName(normalizedExplicitName)
        }

        // `/login <password>` 的默认语义就是登录“当前连接名对应的离线账号”，
        // 因此这里显式按连接登录名解析；其他命令不得复用此名称回退。
        return resolveLoginTargetEntry(player)
    }

    /**
     * 仅用于登录目标/会话自动登录/加入提示：按连接登录名查找离线账号。
     *
     * 这些路径的目标账号本来就是当前连接名；不用于已登录状态下的改密/邮箱/TOTP/注销等操作。
     */
    private fun resolveLoginTargetEntry(player: Player): OfflineAuthEntry? {
        val normalizedName = player.username.trim().lowercase(Locale.ROOT)
        if (normalizedName.isNotEmpty()) {
            repository.getByName(normalizedName)?.let { return it }
        }
        // 兼容等待区桥接预解析身份：如离线 /rename 后重连，客户端登录成功名已切换为正式档案名，
        // 但代理连接名可能仍是原登录名；当前名未注册时回退到 loginSuccessIdentity 名称。
        val resolvedName = runCatching {
            playerAccessor.getByPlayer(player).loginSuccessIdentity.name
        }.getOrNull()?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (resolvedName.isEmpty() || resolvedName == normalizedName) {
            return null
        }
        return repository.getByName(resolvedName)
    }

    private fun missingLoginEntryMessage(currentName: String, explicitUsername: String?): Component {
        val requestedUsername = explicitUsername?.trim()?.takeUnless { it.isEmpty() }
        return if (requestedUsername != null) {
            OfflineAuthMessages.loginAccountNotFound(requestedUsername)
        } else {
            OfflineAuthMessages.loginCurrentNameNotRegistered(currentName)
        }
    }

    /**
     * 严格解析当前会话的离线账号记录。
     *
     * 只允许使用：
     * 1. 已 attach 的 User UUID；
     * 2. 当前会话已提交凭证的绑定 UUID 或 registrationName（待绑定凭证不回查名称，避免命中他人记录）。
     *
     * 绝不使用 `player.username` 回退；无法确定时返回 null，由调用方给出明确提示。
     */
    private fun resolveEntryByPlayer(player: Player): OfflineAuthEntry? {
        return (lookupEntryByPlayer(player) as? EntryLookup.Found)?.entry
    }

    private fun lookupEntryByPlayer(player: Player): EntryLookup {
        val hyperPlayer = playerAccessor.getByPlayer(player)
        val attachedUserUUID = userService.getAttachedUser(hyperPlayer)?.id
        if (attachedUserUUID != null) {
            val entry = repository.getByProfileId(attachedUserUUID)
            return if (entry != null) {
                EntryLookup.Found(entry)
            } else {
                EntryLookup.Unavailable(UnavailableReason.ATTACHED_WITHOUT_OFFLINE_ENTRY)
            }
        }

        val offlineCredentials = hyperPlayer.getSubmittedCredentials().filterIsInstance<OfflineHyperZoneCredential>()
        if (offlineCredentials.isEmpty()) {
            return EntryLookup.Unavailable(UnavailableReason.NO_SESSION_CONTEXT)
        }

        val resolvedEntries = LinkedHashMap<Int, OfflineAuthEntry>()
        for (credential in offlineCredentials) {
            val boundUserUUID = credential.getBoundUserUUID()
            if (boundUserUUID != null) {
                repository.getByProfileId(boundUserUUID)?.let { resolvedEntries[it.id] = it }
                continue
            }
            // 待绑定凭证尚未落库，不能按名称命中任何已有记录（否则可能作用到他人账号）。
            if (credential.pendingRegistrationIdOrNull() != null) {
                continue
            }
            val registrationName = credential.getRegistrationName()
                .trim()
                .takeUnless { it.isEmpty() }
                ?: continue
            repository.getByName(registrationName.lowercase(Locale.ROOT))?.let { resolvedEntries[it.id] = it }
        }

        return when (resolvedEntries.size) {
            0 -> EntryLookup.Unavailable(UnavailableReason.NO_SESSION_CONTEXT)
            1 -> EntryLookup.Found(resolvedEntries.values.first())
            else -> EntryLookup.Unavailable(UnavailableReason.AMBIGUOUS_CONTEXT)
        }
    }

    private fun withEntry(player: Player, block: (OfflineAuthEntry) -> Result): Result {
        return when (val lookup = lookupEntryByPlayer(player)) {
            is EntryLookup.Found -> block(lookup.entry)
            is EntryLookup.Unavailable -> Result(false, unavailableMessage(lookup.reason))
        }
    }

    private fun unavailableMessage(reason: UnavailableReason): Component {
        return when (reason) {
            UnavailableReason.NO_SESSION_CONTEXT -> OfflineAuthMessages.ACCOUNT_CONTEXT_MISSING
            UnavailableReason.ATTACHED_WITHOUT_OFFLINE_ENTRY -> OfflineAuthMessages.OFFLINE_PASSWORD_NOT_SET
            UnavailableReason.AMBIGUOUS_CONTEXT -> OfflineAuthMessages.ACCOUNT_CONTEXT_AMBIGUOUS
        }
    }

    private fun resolveSessionEntry(player: Player, hyperPlayer: HyperZonePlayer): OfflineAuthEntry? {
        val submittedOffline = hyperPlayer.getSubmittedCredentials().filterIsInstance<OfflineHyperZoneCredential>()
        if (submittedOffline.any { it.pendingRegistrationIdOrNull() != null && it.getBoundUserUUID() == null }) {
            // 待绑定注册流程进行中，不进行短期会话自动登录；由待绑定补全流程处理。
            return null
        }
        return when (val lookup = lookupEntryByPlayer(player)) {
            is EntryLookup.Found -> lookup.entry
            is EntryLookup.Unavailable -> if (lookup.reason == UnavailableReason.NO_SESSION_CONTEXT) {
                resolveLoginTargetEntry(player)
            } else {
                null
            }
        }
    }

    private fun resolveRecoveryEntry(player: Player): OfflineAuthEntry? {
        val targetUserUUID = recoveryTargetByPlayer[playerKey(player)]
        if (targetUserUUID != null) {
            val entry = repository.getByProfileId(targetUserUUID)
            if (entry == null) {
                recoveryTargetByPlayer.remove(playerKey(player))
                return null
            }
            return entry
        }
        return resolveEntryByPlayer(player)
    }

    private fun playerKey(player: Player): String {
        return player.username.trim().lowercase(Locale.ROOT)
    }

    private fun clearRecoveryTarget(player: Player) {
        recoveryTargetByPlayer.remove(playerKey(player))
    }

    private fun createPendingOfflineCredential(
        hyperZonePlayer: HyperZonePlayer,
        registrationName: String,
        normalizedName: String,
        password: String
    ): OfflineHyperZoneCredential {
        // With single-credential semantics, reuse the existing pending registration UUID if
        // the player already holds an offline credential for the same name; otherwise create new.
        val existingOffline = hyperZonePlayer.getSubmittedCredentials()
            .filterIsInstance<OfflineHyperZoneCredential>()
            .firstOrNull { it.pendingRegistrationIdOrNull() != null && it.matchesNormalizedName(normalizedName) }
        val pendingRegistrationId = existingOffline?.pendingRegistrationIdOrNull() ?: UUID.randomUUID()

        pendingRegistrations.put(
            PendingOfflineRegistrationManager.PendingOfflineRegistration(
                credentialUuid = pendingRegistrationId,
                normalizedName = normalizedName,
                passwordHash = hashPassword(password),
                hashFormat = HASH_FORMAT_SHA256
            )
        )

        return offlineCredential(
            normalizedName = normalizedName,
            registrationName = registrationName,
            pendingRegistrationId = pendingRegistrationId
        )
    }

    /**
     * 提交离线凭证；若当前会话已有离线凭证（例如待绑定凭证），显式替换而不是重复提交。
     */
    private fun submitOrReplaceOfflineCredential(
        hyperPlayer: HyperZonePlayer,
        credential: OfflineHyperZoneCredential
    ) {
        val existingOffline = hyperPlayer.getSubmittedCredentials()
            .filterIsInstance<OfflineHyperZoneCredential>()
            .firstOrNull { it.channelId == CHANNEL_ID }
        val flow = HyperZoneCredentialFlowProvider.get()
        if (existingOffline != null) {
            flow.replaceCredential(hyperPlayer, existingOffline.channelId, credential)
            val oldPendingId = existingOffline.pendingRegistrationIdOrNull()
            val newPendingId = credential.pendingRegistrationIdOrNull()
            if (oldPendingId != null && oldPendingId != newPendingId) {
                pendingRegistrations.remove(oldPendingId)
            }
            return
        }
        flow.submitCredential(hyperPlayer, credential)
    }

    private fun normalizeEmail(email: String): String? {
        val candidate = email.trim().lowercase(Locale.ROOT)
        if (!EMAIL_PATTERN.matches(candidate)) {
            return null
        }
        return candidate
    }

    private fun ensureEmailFeatureEnabled(): Result? {
        if (!AuthOfflineConfigLoader.getConfig().main.email.enabled) {
            return Result(false, OfflineAuthMessages.EMAIL_DISABLED)
        }
        return null
    }

    private fun ensureTotpFeatureEnabled(): Result? {
        if (!AuthOfflineConfigLoader.getConfig().main.totp.enabled) {
            return Result(false, OfflineAuthMessages.TOTP_DISABLED_BY_CONFIG)
        }
        return null
    }

    private fun componentFromThrowable(throwable: Throwable, fallback: Component): Component {
        val reason = throwable.message?.takeUnless { it.isBlank() }
        return if (reason != null) {
            OfflineAuthMessages.errorWithReason(reason)
        } else {
            fallback
        }
    }

    private fun generateRecoveryCode(length: Int): String {
        val resolvedLength = length.coerceAtLeast(4)
        return buildString(resolvedLength) {
            repeat(resolvedLength) {
                append(RECOVERY_CODE_CHARS[secureRandom.nextInt(RECOVERY_CODE_CHARS.length)])
            }
        }
    }

    private fun deliverRecoveryCode(
        playerName: String,
        email: String,
        code: String,
        expireAt: Long
    ): OfflineAuthEmailSender.DeliveryResult {
        val remainingMillis = (expireAt - System.currentTimeMillis()).coerceAtLeast(0L)
        // 向上取整，避免刚生成就因毫秒差被显示为 14 分钟。
        val expireMinutes = ((remainingMillis + 59_999L) / 60_000L).coerceAtLeast(1L)
        val mailMessage = OfflineAuthEmailSender.RecoveryCodeMailMessage(
            playerName = playerName,
            email = email,
            recoveryCode = code,
            expireMinutes = expireMinutes
        )
        val result = emailSender.sendRecoveryCode(mailMessage)
        if (!result.success) {
            logger.warning("离线找回邮件发送失败: player=$playerName email=$email cause=${result.diagnosticMessage}")
        }
        return result
    }

    private fun issueSession(userUUID: UUID, player: Player) {
        val sessionConfig = AuthOfflineConfigLoader.getConfig().main.session
        val entry = repository.getByProfileId(userUUID)
        if (entry != null && isTotpEnabled(entry) && !AuthOfflineConfigLoader.getConfig().main.totp.allowSessionBypass) {
            repository.clearSession(userUUID)
            return
        }
        if (!sessionConfig.enabled) {
            repository.clearSession(userUUID)
            return
        }

        val now = System.currentTimeMillis()
        val sessionIp = if (sessionConfig.bindIp) getPlayerRemoteAddress(player) else null
        val expiresAt = now + sessionConfig.expireMinutes.coerceAtLeast(1) * 60_000L
        repository.issueSession(userUUID, sessionIp, now, expiresAt)
    }

    private fun getPlayerRemoteAddress(player: Player): String {
        val hostAddress = player.remoteAddress.address.hostAddress
        val ipv6ScopeIdx = hostAddress.indexOf('%')
        return if (ipv6ScopeIdx == -1) {
            hostAddress
        } else {
            hostAddress.substring(0, ipv6ScopeIdx)
        }
    }

    private fun publishAuthFailure(
        player: Player,
        authType: AuthenticationFailureEvent.AuthType,
        reason: AuthenticationFailureEvent.Reason,
        reasonMessage: String,
        providerId: String? = null,
        throwableSummary: String? = null
    ) {
        proxy.eventManager.fire(
            AuthenticationFailureEvent(
                userName = player.username,
                playerIp = getPlayerRemoteAddress(player),
                authType = authType,
                reason = reason,
                reasonMessage = reasonMessage,
                providerId = providerId,
                throwableSummary = throwableSummary
            )
        )
    }

    private fun isTotpEnabled(entry: OfflineAuthEntry): Boolean {
        return !entry.totpSecret.isNullOrBlank()
    }

    companion object {
        private const val HASH_FORMAT_PLAIN = "plain"
        private const val HASH_FORMAT_SHA256 = "sha256"
        private const val HASH_FORMAT_AUTHME = "authme"
        private const val CHANNEL_ID = "offline"
        private val EMAIL_PATTERN = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+$")
        private const val RECOVERY_CODE_CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    }

    private fun offlineCredential(
        normalizedName: String,
        registrationName: String = normalizedName,
        userUUID: UUID? = null,
        pendingRegistrationId: UUID? = null
    ): OfflineHyperZoneCredential {
        return OfflineHyperZoneCredential(
            repository = repository,
            pendingRegistrations = pendingRegistrations,
            registrationName = registrationName,
            normalizedName = normalizedName,
            knownUserUUID = userUUID,
            pendingRegistrationId = pendingRegistrationId,
            passProfileCreateUuid = AuthOfflineConfigLoader.getConfig().main.passOfflineUuidToProfileResolve
        )
    }
}
