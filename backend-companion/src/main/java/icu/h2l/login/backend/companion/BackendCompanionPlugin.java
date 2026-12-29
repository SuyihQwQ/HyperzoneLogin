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

package icu.h2l.login.backend.companion;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;

/**
 * HyperZoneLogin 后端配合插件。
 *
 * 监听代理通过 {@code hzl:backend-skin} 发来的晚到皮肤更新，把最新的 textures property
 * 写入 Bukkit PlayerProfile，让后端侧插件（皮肤渲染、计分板、Tab 等）也能看到最新皮肤。
 * 主要用于 legacy / bungeeguard 等非 modern 转发模式：这些模式的转发信息只在 Handshake
 * 时发送一次，晚到皮肤无法自动重发。
 */
public final class BackendCompanionPlugin extends JavaPlugin implements PluginMessageListener {
    public static final String CHANNEL = "hzl:backend-skin";
    private static final int PROTOCOL_VERSION = 1;

    @Override
    public void onEnable() {
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        getLogger().info("HyperZoneLogin backend companion enabled (channel=" + CHANNEL + ")");
    }

    @Override
    public void onDisable() {
        getServer().getMessenger().unregisterIncomingPluginChannel(this, CHANNEL, this);
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, byte @NotNull [] message) {
        if (!CHANNEL.equals(channel)) {
            return;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            int version = in.readUnsignedByte();
            if (version != PROTOCOL_VERSION) {
                return;
            }
            String uuid = in.readUTF();
            String name = in.readUTF();
            String textureValue = in.readUTF();
            String textureSignature = in.readUTF();

            if (!player.getUniqueId().toString().equalsIgnoreCase(uuid)) {
                getLogger().warning("Ignoring hzl:backend-skin for " + name + ": UUID does not match listener player");
                return;
            }
            if (textureValue.isEmpty()) {
                return;
            }

            PlayerProfile profile = player.getPlayerProfile();
            profile.removeProperty("textures");
            if (textureSignature.isEmpty()) {
                profile.setProperty(new ProfileProperty("textures", textureValue));
            } else {
                profile.setProperty(new ProfileProperty("textures", textureValue, textureSignature));
            }
            player.setPlayerProfile(profile);
            getLogger().fine("Applied late skin update for " + name);
        } catch (IOException | RuntimeException exception) {
            getLogger().warning("Failed to handle hzl:backend-skin message: " + exception.getMessage());
        }
    }
}
