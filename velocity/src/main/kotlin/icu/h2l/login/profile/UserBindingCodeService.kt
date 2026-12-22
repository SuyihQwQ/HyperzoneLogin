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

package icu.h2l.login.profile

import icu.h2l.api.db.User
import icu.h2l.api.message.HyperZoneMessagePlaceholder
import icu.h2l.api.message.HyperZoneMessageService
import icu.h2l.api.message.HyperZoneMessageServiceProvider
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.api.profile.HyperZoneUserService
import icu.h2l.login.HyperZoneLoginMain
import icu.h2l.login.database.helper.BindingCodeStore
import icu.h2l.login.manager.LoginManager
import icu.h2l.login.message.MessageKeys
import icu.h2l.login.player.VelocityHyperZonePlayer
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import java.security.SecureRandom
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class UserBindingCodeService(
    private val store: BindingCodeStore,
    private val userService: HyperZoneUserService,
    private val loginManager: LoginManager,
) {
    data class Result(
        val success: Boolean,
        val message: Component
    )

    private val secureRandom = SecureRandom()
    private val codeLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val profileLocks = ConcurrentHashMap<String, ReentrantLock>()

    private val messages: HyperZoneMessageService
        get() = HyperZoneMessageServiceProvider.get()

    fun generate(player: HyperZonePlayer): Result {
        val attachedUser = userService.getAttachedUser(player)
            ?: return Result(false, messages.render(player, MessageKeys.BindCode.GENERATE_NO_USER))

        val lockKey = attachedUser.id.toString()
        val lock = profileLocks.computeIfAbsent(lockKey) { ReentrantLock() }
        try {
            return lock.withLock {
                store.findCode(attachedUser.id)?.let { existingCode ->
                    return@withLock Result(true, existingCodeMessage(player, existingCode, displayName(player)))
                }

                repeat(10) {
                    val code = randomCode()
                    if (store.replace(code, attachedUser.id, System.currentTimeMillis())) {
                        return@withLock Result(true, generatedMessage(player, code, displayName(player)))
                    }
                }

                Result(false, messages.render(player, MessageKeys.BindCode.GENERATE_FAILED))
            }
        } finally {
            if (!lock.isLocked && !lock.hasQueuedThreads()) {
                profileLocks.remove(lockKey, lock)
            }
        }
    }

    fun use(player: HyperZonePlayer, rawCode: String): Result {
        val code = normalizeCode(rawCode)
        if (code.isBlank()) {
            return Result(false, messages.render(player, MessageKeys.BindCode.USE_EMPTY))
        }

        val lock = codeLocks.computeIfAbsent(code) { ReentrantLock() }
        try {
            return lock.withLock {
                val targetUserUUID = store.findProfileId(code)
                    ?: return@withLock Result(false, messages.render(player, MessageKeys.BindCode.USE_INVALID))

                if (isExpired(code)) {
                    store.consume(code)
                    return@withLock Result(false, messages.render(player, MessageKeys.BindCode.USE_EXPIRED))
                }

                val attachedUser = userService.getAttachedUser(player)
                if (attachedUser != null) {
                    return@withLock mergeAttachedUser(player, attachedUser, targetUserUUID, code)
                }

                if (player.getSubmittedCredentials().isEmpty()) {
                    return@withLock Result(false, messages.render(player, MessageKeys.BindCode.USE_NO_CREDENTIALS))
                }

                val boundUser = try {
                    userService.bindSubmittedCredentials(player, targetUserUUID)
                } catch (t: Throwable) {
                    val reason = t.message?.takeUnless { it.isBlank() }
                    return@withLock Result(
                        false,
                        if (reason == null) {
                            messages.render(player, MessageKeys.BindCode.USE_BIND_FAILED)
                        } else {
                            messages.render(
                                player,
                                MessageKeys.BindCode.USE_BIND_FAILED_WITH_REASON,
                                HyperZoneMessagePlaceholder.text("reason", reason)
                            )
                        }
                    )
                }

                if (!store.consume(code)) {
                    return@withLock Result(false, messages.render(player, MessageKeys.BindCode.USE_CONSUME_FAILED))
                }

                val attached = try {
                    attachUser(player, boundUser.id)
                } catch (throwable: Throwable) {
                    val reason = throwable.message?.takeUnless { it.isBlank() }
                    return@withLock Result(
                        false,
                        if (reason != null) {
                            messages.render(
                                player,
                                MessageKeys.BindCode.USE_ATTACH_FAILED_WITH_REASON,
                                HyperZoneMessagePlaceholder.text("reason", reason)
                            )
                        } else {
                            messages.render(player, MessageKeys.BindCode.USE_ATTACH_FAILED)
                        }
                    )
                }
                attached ?: return@withLock Result(
                    false,
                    messages.render(player, MessageKeys.BindCode.USE_ATTACH_FAILED)
                )

                Result(
                    true,
                    messages.render(
                        player,
                        MessageKeys.BindCode.USE_SUCCESS,
                        HyperZoneMessagePlaceholder.text("profile_name", displayName(player))
                    )
                )
            }
        } finally {
            if (!lock.isLocked && !lock.hasQueuedThreads()) {
                codeLocks.remove(code, lock)
            }
        }
    }

    /**
     * 已 attach 玩家使用绑定码时，把“当前 User”合并到“绑定码目标 User”。
     *
     * 合并方向固定为 `current -> target`：成功后玩家使用目标 User 的身份，
     * 当前 User 的全部数据（InGameProfile、渠道绑定、绑定码等）由核心聚合流程迁移。
     *
     * 该流程不读取也不修改 Credential 的渠道绑定结果；合并成功后绑定码立即销毁。
     */
    private fun mergeAttachedUser(
        player: HyperZonePlayer,
        attachedUser: User,
        targetUserUUID: UUID,
        code: String,
    ): Result {
        if (attachedUser.id == targetUserUUID) {
            return Result(false, messages.render(player, MessageKeys.BindCode.USE_MERGE_SAME))
        }

        val targetUser = userService.getUser(targetUserUUID)
            ?: return Result(false, messages.render(player, MessageKeys.BindCode.USE_INVALID))
        // 记录合并前当前会话正在使用的游戏内身份；合并后该 IGP 会挂到目标 User 下。
        // 在线合并时保持当前会话身份不变，避免 HZL 缓存切到目标 User 的活动 IGP 而代理/后端仍是旧身份
        // （否则皮肤广播等会向客户端写入另一份同名 UUID，导致 tab 双条目并破坏旁观模式）。
        val currentIdentityId = player.activeInGameProfile?.id

        try {
            userService.mergeUsers(attachedUser.id, targetUser.id)
        } catch (throwable: Throwable) {
            val reason = throwable.message?.takeUnless { it.isBlank() }
            return Result(
                false,
                if (reason != null) {
                    messages.render(
                        player,
                        MessageKeys.BindCode.USE_MERGE_FAILED_WITH_REASON,
                        HyperZoneMessagePlaceholder.text("reason", reason)
                    )
                } else {
                    messages.render(player, MessageKeys.BindCode.USE_MERGE_FAILED)
                }
            )
        }

        val attached = try {
            userService.attachUser(player, targetUser.id)
        } catch (throwable: Throwable) {
            val reason = throwable.message?.takeUnless { it.isBlank() }
            return Result(
                false,
                if (reason != null) {
                    messages.render(
                        player,
                        MessageKeys.BindCode.USE_ATTACH_FAILED_WITH_REASON,
                        HyperZoneMessagePlaceholder.text("reason", reason)
                    )
                } else {
                    messages.render(player, MessageKeys.BindCode.USE_ATTACH_FAILED)
                }
            )
        }
        if (attached == null) {
            return Result(false, messages.render(player, MessageKeys.BindCode.USE_ATTACH_FAILED))
        }
        if (currentIdentityId != null) {
            val currentIdentity = runCatching { userService.getInGameProfile(currentIdentityId) }.getOrNull()
            if (currentIdentity != null && currentIdentity.userUUID == targetUser.id) {
                (player as? VelocityHyperZonePlayer)?.bindActiveInGameProfile(currentIdentity)
            }
        }

        if (!store.consume(code)) {
            return Result(false, messages.render(player, MessageKeys.BindCode.USE_CONSUME_FAILED))
        }

        return Result(
            true,
            messages.render(
                player,
                MessageKeys.BindCode.USE_MERGE_SUCCESS,
                HyperZoneMessagePlaceholder.text("profile_name", displayName(player))
            )
        )
    }

    private fun generatedMessage(player: HyperZonePlayer, code: String, profileName: String): Component {
        return bindingCodeMessage(
            player = player,
            code = code,
            profileName = profileName,
            headerKey = MessageKeys.BindCode.GENERATED_HEADER,
            footerKey = MessageKeys.BindCode.GENERATED_FOOTER,
        )
    }

    private fun existingCodeMessage(player: HyperZonePlayer, code: String, profileName: String): Component {
        return bindingCodeMessage(
            player = player,
            code = code,
            profileName = profileName,
            headerKey = MessageKeys.BindCode.EXISTING_HEADER,
            footerKey = MessageKeys.BindCode.EXISTING_FOOTER,
        )
    }

    private fun bindingCodeMessage(
        player: HyperZonePlayer,
        code: String,
        profileName: String,
        headerKey: String,
        footerKey: String,
    ): Component {
        return Component.empty()
            .append(messages.render(player, headerKey))
            .append(Component.newline())
            .append(
                Component.text(code, NamedTextColor.AQUA, TextDecoration.BOLD)
                    .clickEvent(ClickEvent.copyToClipboard(code))
                    .hoverEvent(
                        HoverEvent.showText(messages.render(player, MessageKeys.BindCode.GENERATED_HOVER_COPY))
                    )
                    .insertion(code)
            )
            .append(Component.newline())
            .append(
                messages.render(
                    player,
                    footerKey,
                    HyperZoneMessagePlaceholder.text("profile_name", profileName)
                )
            )
    }

    private fun isExpired(code: String): Boolean {
        val expireMinutes = HyperZoneLoginMain.getCoreConfig().bindingCode.expireMinutes
        if (expireMinutes <= 0) {
            return false
        }
        val createdAt = store.findCreatedAt(code) ?: return false
        val expireMillis = expireMinutes * 60_000L
        return System.currentTimeMillis() - createdAt > expireMillis
    }

    private fun randomCode(length: Int = 10): String {
        return buildString(length) {
            repeat(length) {
                append(BIND_CODE_CHARS[secureRandom.nextInt(BIND_CODE_CHARS.length)])
            }
        }
    }

    private fun normalizeCode(rawCode: String): String {
        return rawCode.trim().uppercase(Locale.ROOT)
    }

    private fun attachUser(player: HyperZonePlayer, userUUID: UUID) =
        loginManager.attachUser(player, userUUID)

    companion object {
        private const val BIND_CODE_CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    }

    private fun displayName(player: HyperZonePlayer): String {
        return player.activeInGameProfile?.name ?: player.logLabel
    }
}
