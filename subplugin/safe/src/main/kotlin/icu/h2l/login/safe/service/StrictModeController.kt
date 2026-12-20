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

package icu.h2l.login.safe.service

import icu.h2l.login.safe.config.StrictModeSettings
import java.util.ArrayDeque

/**
 * 自动高峰防护模式。
 *
 * 每次尝试都会从 [settings] 读取最新配置，因此配置热重载后立即生效；
 * 计数窗口有界，过期时间戳在每次访问时惰性清理。
 */
class StrictModeController(
    private val settings: () -> StrictModeSettings,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val logger: java.util.logging.Logger,
) {
    data class StrictModeState(
        val active: Boolean,
        val remainingSeconds: Long = 0,
    )

    private val lock = Any()
    private val globalAttempts = ArrayDeque<Long>()
    private var activeUntil = 0L
    private var announcedActive = false

    constructor(
        enabled: Boolean,
        windowSeconds: Int,
        triggerAttempts: Int,
        recoverAfterSeconds: Int,
        logger: java.util.logging.Logger,
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this(
        settings = {
            StrictModeSettings(
                enabled = enabled,
                triggerAttempts = triggerAttempts,
                windowSeconds = windowSeconds,
                recoverAfterSeconds = recoverAfterSeconds,
            )
        },
        clock = clock,
        logger = logger,
    )

    fun recordAttemptAndGetState(): StrictModeState {
        val current = settings()
        val now = clock()
        synchronized(lock) {
            if (!current.enabled) {
                return StrictModeState(false)
            }

            val windowMillis = current.windowSeconds.coerceAtLeast(1) * 1000L
            cleanupLocked(now, windowMillis)
            globalAttempts.addLast(now)
            val trigger = current.triggerAttempts.coerceAtLeast(1)
            if (globalAttempts.size >= trigger) {
                val nextActiveUntil = now + current.recoverAfterSeconds.coerceAtLeast(1) * 1000L
                val previous = activeUntil
                activeUntil = maxOf(activeUntil, nextActiveUntil)
                if (nextActiveUntil > previous && !announcedActive) {
                    announcedActive = true
                    logger.warning("Safe strict mode 已启用：检测到短时间内大量连接请求")
                }
            }
            return currentStateLocked(now)
        }
    }

    private fun currentStateLocked(now: Long): StrictModeState {
        val deadline = activeUntil
        if (deadline <= now) {
            if (announcedActive) {
                announcedActive = false
                logger.info("Safe strict mode 已恢复到普通模式")
            }
            return StrictModeState(false)
        }
        return StrictModeState(true, ((deadline - now) / 1000).coerceAtLeast(1))
    }

    private fun cleanupLocked(now: Long, windowMillis: Long) {
        while (true) {
            val head = globalAttempts.peekFirst() ?: break
            if (now - head < windowMillis) {
                break
            }
            globalAttempts.removeFirst()
        }
    }

    /** 供测试/诊断使用：当前窗口内记录的全局尝试次数。 */
    internal fun trackedAttemptCount(): Int = synchronized(lock) { globalAttempts.size }
}
