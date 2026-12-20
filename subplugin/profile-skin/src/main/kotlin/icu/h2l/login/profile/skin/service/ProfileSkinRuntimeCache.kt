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

package icu.h2l.login.profile.skin.service

import icu.h2l.api.log.warn
import icu.h2l.api.player.HyperZonePlayer
import icu.h2l.login.profile.skin.data.ProfileSkinTextures
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 玩家皮肤纹理的内存缓存加载器；仅从数据库读取，不涉及业务编排。
 */
fun interface ProfileSkinTextureLoader {
    fun load(userUUID: UUID): ProfileSkinTextures?
}

/**
 * 登录会话级皮肤纹理内存缓存。
 *
 * `ProfilePropertiesApplyEvent` 在事件循环上同步触发，因此不能在该回调里查数据库：
 * - 预处理阶段（[markResolved]）把本次会话确定的纹理直接写入内存；
 * - attach 阶段若无预处理结果，则通过 [preload] 在后台线程按 userUUID 预取
 *   `skin_profile -> skin_cache` 的纹理；
 * - apply 阶段只调用 [get] 读取内存，未命中时由调用方降级，不阻塞事件循环。
 *
 * 所有异步预取结果都会校验会话条目与版本号，避免旧请求覆盖新结果。
 */
class ProfileSkinRuntimeCache(
    private val loader: ProfileSkinTextureLoader,
    private val executor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "profile-skin-cache-loader").apply { isDaemon = true }
    }
) : AutoCloseable {

    private class Entry {
        var textures: ProfileSkinTextures? = null
        var userUUID: UUID? = null
        var version: Long = 0L
    }

    private val entries = ConcurrentHashMap<HyperZonePlayer, Entry>()

    /**
     * 记录本次会话已确定的纹理（可来自预处理/恢复/回退），并覆盖同玩家旧缓存。
     */
    fun markResolved(player: HyperZonePlayer, textures: ProfileSkinTextures) {
        val entry = entries.computeIfAbsent(player) { Entry() }
        synchronized(entry) {
            entry.version++
            entry.textures = textures
        }
    }

    /**
     * 当前玩家是否已有本会话的纹理记录（即使纹理不可注入，也代表本次预处理已给出结论）。
     */
    fun hasEntry(player: HyperZonePlayer): Boolean {
        return entries.containsKey(player)
    }

    /**
     * 读取内存中的纹理；不存在或尚未预取完成时返回 null。
     */
    fun get(player: HyperZonePlayer): ProfileSkinTextures? {
        val entry = entries[player] ?: return null
        return synchronized(entry) { entry.textures }
    }

    /**
     * 异步预取指定 userUUID 的皮肤纹理并写入内存缓存。
     *
     * 会先清空当前条目的旧纹理并递增版本号；后台加载完成后仅当条目未被替换、
     * 且版本号仍匹配时才写回结果。
     */
    fun preload(player: HyperZonePlayer, userUUID: UUID) {
        val entry = entries.computeIfAbsent(player) { Entry() }
        val version: Long
        synchronized(entry) {
            entry.version++
            version = entry.version
            entry.userUUID = userUUID
            entry.textures = null
        }

        executor.execute {
            val loaded = runCatching { loader.load(userUUID) }.onFailure { throwable ->
                warn {
                    "[ProfileSkinFlow] async skin preload failed: player=${player.logLabel}, profile=$userUUID, reason=${throwable.message}"
                }
            }.getOrNull()

            synchronized(entry) {
                if (entries[player] === entry && entry.version == version && entry.userUUID == userUUID) {
                    entry.textures = loaded
                }
            }
        }
    }

    /**
     * 移除玩家的会话缓存（断线时调用）。
     */
    fun remove(player: HyperZonePlayer) {
        entries.remove(player)
    }

    override fun close() {
        entries.clear()
        (executor as? ExecutorService)?.shutdownNow()
    }
}
