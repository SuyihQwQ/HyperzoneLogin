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

import icu.h2l.login.safe.config.CooldownSettings
import java.util.ArrayDeque
import java.util.HashMap

/**
 * 按 IP 记录违规次数并触发临时冷却。
 *
 * 内存有界策略：
 * - 访问 IP 时惰性清理过期冷却与过期违规时间戳；
 * - 周期性 sweep 清理所有过期记录；
 * - 跟踪 IP 总数超过 [maxTrackedIps] 时优先清理过期项，仍超限则淘汰最久未活动的 IP。
 *
 * 计数判定与写入在同一把锁内完成；窗口/阈值/冷却时长每次从 [settings] 读取，
 * 因此配置热重载后立即生效。
 */
class IpCooldownManager(
    private val settings: () -> CooldownSettings,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxTrackedIps: Int = DEFAULT_MAX_TRACKED_IPS,
) {
    data class CooldownState(
        val blocked: Boolean,
        val remainingSeconds: Long,
    )

    private val lock = Any()
    private val attemptsByIp = HashMap<String, ArrayDeque<Long>>()
    private val blockedUntilByIp = HashMap<String, Long>()
    private var lastSweepAt = 0L
    private var operationsSinceSweep = 0
    private val capacity = maxTrackedIps.coerceAtLeast(1)

    constructor(
        enabled: Boolean,
        windowSeconds: Int,
        triggerAttempts: Int,
        cooldownSeconds: Int,
        clock: () -> Long = { System.currentTimeMillis() },
        maxTrackedIps: Int = DEFAULT_MAX_TRACKED_IPS,
    ) : this(
        settings = {
            CooldownSettings(
                enabled = enabled,
                triggerAttempts = triggerAttempts,
                windowSeconds = windowSeconds,
                cooldownSeconds = cooldownSeconds,
            )
        },
        clock = clock,
        maxTrackedIps = maxTrackedIps,
    )

    fun getCooldownState(ip: String): CooldownState? {
        val current = settings()
        if (!current.enabled) {
            return null
        }
        val now = clock()
        val windowMillis = current.windowSeconds.coerceAtLeast(1) * 1000L

        synchronized(lock) {
            maybeSweepLocked(now, windowMillis)
            cleanupBlockedLocked(ip, now)
            val blockedUntil = blockedUntilByIp[ip] ?: return null
            val remainingMillis = blockedUntil - now
            if (remainingMillis <= 0L) {
                blockedUntilByIp.remove(ip)
                return null
            }
            return CooldownState(true, (remainingMillis / 1000).coerceAtLeast(1))
        }
    }

    fun recordViolation(ip: String): CooldownState? {
        val current = settings()
        if (!current.enabled) {
            return null
        }
        val now = clock()
        val windowMillis = current.windowSeconds.coerceAtLeast(1) * 1000L
        val triggerAttempts = current.triggerAttempts.coerceAtLeast(1)
        val cooldownMillis = current.cooldownSeconds.coerceAtLeast(1) * 1000L

        synchronized(lock) {
            maybeSweepLocked(now, windowMillis)
            ensureCapacityLocked(now, windowMillis)
            val queue = attemptsByIp.getOrPut(ip) { ArrayDeque<Long>() }
            pruneLocked(queue, now, windowMillis)
            queue.addLast(now)
            if (queue.size < triggerAttempts) {
                return null
            }

            val blockedUntil = now + cooldownMillis
            blockedUntilByIp[ip] = blockedUntil
            attemptsByIp.remove(ip)
            return CooldownState(true, current.cooldownSeconds.coerceAtLeast(1).toLong())
        }
    }

    private fun cleanupBlockedLocked(ip: String, now: Long) {
        val blockedUntil = blockedUntilByIp[ip] ?: return
        if (blockedUntil <= now) {
            blockedUntilByIp.remove(ip)
        }
    }

    private fun maybeSweepLocked(now: Long, windowMillis: Long) {
        operationsSinceSweep++
        val due = operationsSinceSweep >= SWEEP_INTERVAL_OPS ||
            now - lastSweepAt >= SWEEP_INTERVAL_MILLIS ||
            trackedIpCountLocked() > capacity
        if (!due) {
            return
        }
        sweepLocked(now, windowMillis)
        lastSweepAt = now
        operationsSinceSweep = 0
    }

    private fun sweepLocked(now: Long, windowMillis: Long) {
        val blockedIterator = blockedUntilByIp.entries.iterator()
        while (blockedIterator.hasNext()) {
            if (blockedIterator.next().value <= now) {
                blockedIterator.remove()
            }
        }

        val attemptsIterator = attemptsByIp.entries.iterator()
        while (attemptsIterator.hasNext()) {
            val entry = attemptsIterator.next()
            pruneLocked(entry.value, now, windowMillis)
            if (entry.value.isEmpty()) {
                attemptsIterator.remove()
            }
        }

        while (trackedIpCountLocked() > capacity) {
            if (!evictOldestLocked(now)) {
                break
            }
        }
    }

    private fun ensureCapacityLocked(now: Long, windowMillis: Long) {
        if (trackedIpCountLocked() < capacity) {
            return
        }
        sweepLocked(now, windowMillis)
        while (trackedIpCountLocked() >= capacity) {
            if (!evictOldestLocked(now)) {
                return
            }
        }
    }

    private fun evictOldestLocked(now: Long): Boolean {
        var candidateIp: String? = null
        var candidateActivity = Long.MAX_VALUE
        val allIps = HashSet<String>(attemptsByIp.keys)
        allIps.addAll(blockedUntilByIp.keys)
        for (ip in allIps) {
            val blockedUntil = blockedUntilByIp[ip]
            val lastAttempt = attemptsByIp[ip]?.peekLast()
            val activity = when {
                blockedUntil != null && blockedUntil > now -> blockedUntil
                lastAttempt != null -> lastAttempt
                else -> Long.MIN_VALUE
            }
            if (activity < candidateActivity) {
                candidateActivity = activity
                candidateIp = ip
            }
        }
        if (candidateIp == null) {
            return false
        }
        attemptsByIp.remove(candidateIp)
        blockedUntilByIp.remove(candidateIp)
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

    private fun trackedIpCountLocked(): Int {
        if (attemptsByIp.isEmpty()) {
            return blockedUntilByIp.size
        }
        if (blockedUntilByIp.isEmpty()) {
            return attemptsByIp.size
        }
        val all = HashSet<String>(attemptsByIp.keys)
        all.addAll(blockedUntilByIp.keys)
        return all.size
    }

    /** 供测试/诊断使用：当前仍被跟踪的 IP 数量。 */
    internal fun trackedIpCount(): Int = synchronized(lock) { trackedIpCountLocked() }

    /** 供测试/诊断使用：指定 IP 是否仍被跟踪。 */
    internal fun isTrackingIp(ip: String): Boolean = synchronized(lock) {
        attemptsByIp.containsKey(ip) || blockedUntilByIp.containsKey(ip)
    }

    companion object {
        const val DEFAULT_MAX_TRACKED_IPS: Int = 4096
        private const val SWEEP_INTERVAL_OPS: Int = 256
        private const val SWEEP_INTERVAL_MILLIS: Long = 30_000L
    }
}
