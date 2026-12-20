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

import icu.h2l.login.safe.config.RateLimitSettings
import java.util.ArrayDeque
import java.util.HashMap

/**
 * 滑动窗口连接频率限制器。
 *
 * 内存有界策略：
 * - 惰性清理：每次访问某个 key 时移除该 key 的过期时间戳；
 * - 周期性 sweep：每 [SWEEP_INTERVAL_OPS] 次访问或距上次 sweep 超过
 *   [SWEEP_INTERVAL_MILLIS] 时清理全部过期 key；
 * - 容量上限：跟踪 key 数超过 [maxTrackedKeys] 时按最后尝试时间淘汰最旧的非保护 key。
 *
 * 所有读写都在同一把锁内完成，窗口计数判定与写入是原子的。
 */
class ConnectionRateLimiter(
    private val settings: () -> RateLimitSettings,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS,
    private val protectedKeys: Set<String> = emptySet(),
) {
    private val lock = Any()
    private val attemptsByKey = HashMap<String, ArrayDeque<Long>>()
    private var lastSweepAt = 0L
    private var operationsSinceSweep = 0
    private val capacity = maxTrackedKeys.coerceAtLeast(1)

    constructor(
        windowSeconds: Int,
        maxAttempts: Int,
        clock: () -> Long = { System.currentTimeMillis() },
        maxTrackedKeys: Int = DEFAULT_MAX_TRACKED_KEYS,
        protectedKeys: Set<String> = emptySet(),
    ) : this(
        settings = { RateLimitSettings(maxAttempts = maxAttempts, windowSeconds = windowSeconds) },
        clock = clock,
        maxTrackedKeys = maxTrackedKeys,
        protectedKeys = protectedKeys,
    )

    fun tryAcquire(key: String): Boolean {
        val current = settings()
        val windowMillis = current.windowSeconds.coerceAtLeast(1) * 1000L
        val maxAttempts = current.maxAttempts.coerceAtLeast(1)
        val now = clock()

        synchronized(lock) {
            maybeSweepLocked(now, windowMillis)
            val existing = attemptsByKey[key]
            if (existing == null) {
                ensureCapacityLocked(now, windowMillis)
                val queue = ArrayDeque<Long>()
                queue.addLast(now)
                attemptsByKey[key] = queue
                return true
            }

            pruneLocked(existing, now, windowMillis)
            if (existing.size >= maxAttempts) {
                return false
            }
            existing.addLast(now)
            return true
        }
    }

    private fun maybeSweepLocked(now: Long, windowMillis: Long) {
        operationsSinceSweep++
        val due = operationsSinceSweep >= SWEEP_INTERVAL_OPS ||
            now - lastSweepAt >= SWEEP_INTERVAL_MILLIS ||
            attemptsByKey.size > capacity
        if (!due) {
            return
        }

        val iterator = attemptsByKey.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            pruneLocked(entry.value, now, windowMillis)
            if (entry.value.isEmpty()) {
                iterator.remove()
            }
        }
        while (attemptsByKey.size > capacity) {
            if (!evictOldestLocked()) {
                break
            }
        }
        lastSweepAt = now
        operationsSinceSweep = 0
    }

    private fun ensureCapacityLocked(now: Long, windowMillis: Long) {
        if (attemptsByKey.size < capacity) {
            return
        }
        // 先尝试清理过期项，再淘汰最旧的非保护 key，保证不会无限增长。
        val iterator = attemptsByKey.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            pruneLocked(entry.value, now, windowMillis)
            if (entry.value.isEmpty()) {
                iterator.remove()
            }
        }
        while (attemptsByKey.size >= capacity) {
            if (!evictOldestLocked()) {
                return
            }
        }
    }

    private fun evictOldestLocked(): Boolean {
        var candidateKey: String? = null
        var candidateLastAttempt = Long.MAX_VALUE
        for ((key, queue) in attemptsByKey) {
            if (key in protectedKeys) {
                continue
            }
            val lastAttempt = queue.peekLast() ?: Long.MIN_VALUE
            if (lastAttempt < candidateLastAttempt) {
                candidateLastAttempt = lastAttempt
                candidateKey = key
            }
        }
        if (candidateKey == null) {
            return false
        }
        attemptsByKey.remove(candidateKey)
        return true
    }

    private fun pruneLocked(queue: ArrayDeque<Long>, now: Long, windowMillis: Long) {
        while (true) {
            val head = queue.peekFirst() ?: break
            if (now - head < windowMillis) {
                break
            }
            queue.removeFirst()
        }
    }

    /** 供测试/诊断使用：当前仍被跟踪的 key 数量。 */
    internal fun trackedKeyCount(): Int = synchronized(lock) { attemptsByKey.size }

    /** 供测试/诊断使用：指定 key 是否仍被跟踪。 */
    internal fun isTracking(key: String): Boolean = synchronized(lock) { attemptsByKey.containsKey(key) }

    companion object {
        const val GLOBAL_KEY: String = "global"
        const val DEFAULT_MAX_TRACKED_KEYS: Int = 4096
        private const val SWEEP_INTERVAL_OPS: Int = 256
        private const val SWEEP_INTERVAL_MILLIS: Long = 30_000L
    }
}
