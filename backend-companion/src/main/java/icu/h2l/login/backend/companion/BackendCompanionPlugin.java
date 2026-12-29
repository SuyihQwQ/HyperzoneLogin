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

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

/**
 * HyperZoneLogin Bukkit 后端配合插件。
 *
 * 监听代理通过 {@code hzl:backend-skin} 发来的晚到皮肤更新，把最新的 textures property
 * 写入后端 Player 的 GameProfile，让后端侧插件（皮肤渲染、计分板、Tab 等）也能看到最新皮肤。
 *
 * 只依赖 Bukkit API（不使用 Paper 专属的 PlayerProfile API）：优先走 Paper 的
 * PlayerProfile API（反射，不编译依赖），否则回退到 CraftPlayer/NMS GameProfile 反射，
 * 兼容 Spigot/Bukkit 1.8+ 等老版本服务端。
 */
public final class BackendCompanionPlugin extends JavaPlugin implements PluginMessageListener {
    public static final String CHANNEL = "hzl:backend-skin";
    private static final int PROTOCOL_VERSION = 1;
    private static final String GAME_PROFILE_CLASS = "com.mojang.authlib.GameProfile";
    private static final String PROPERTY_CLASS = "com.mojang.authlib.properties.Property";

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
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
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

            if (tryApplyPaperProfile(player, textureValue, textureSignature)) {
                getLogger().fine("Applied late skin update (Paper PlayerProfile) for " + name);
                return;
            }
            if (tryApplyGameProfile(player, textureValue, textureSignature)) {
                getLogger().fine("Applied late skin update (GameProfile) for " + name);
                return;
            }
            getLogger().warning("Failed to apply hzl:backend-skin for " + name + ": no supported player profile API found");
        } catch (IOException | RuntimeException exception) {
            getLogger().warning("Failed to handle hzl:backend-skin message: " + exception.getMessage());
        }
    }

    /** Paper 的 PlayerProfile API（按字段名反射，不在编译期引用 Paper 专属类）。 */
    private boolean tryApplyPaperProfile(Player player, String value, String signature) {
        try {
            Object playerProfile = invokeNoArg(player.getClass(), player, "getPlayerProfile");
            if (playerProfile == null) {
                return false;
            }
            Class<?> profileClass = playerProfile.getClass();
            Class<?> propertyClass = Class.forName("com.destroystokyo.paper.profile.ProfileProperty");
            Object property = createProperty(propertyClass, value, signature);
            if (property == null) {
                return false;
            }
            Method remove = findMethod(profileClass, "removeProperty", 1);
            if (remove != null) {
                remove.invoke(playerProfile, "textures");
            }
            Method setProperty = findMethod(profileClass, "setProperty", 1);
            if (setProperty == null || !setProperty.getParameterTypes()[0].isInstance(property)) {
                return false;
            }
            setProperty.invoke(playerProfile, property);
            Method setter = findMethod(player.getClass(), "setPlayerProfile", 1);
            if (setter == null || !setter.getParameterTypes()[0].isInstance(playerProfile)) {
                return false;
            }
            setter.invoke(player, playerProfile);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Spigot/Bukkit（含 1.8+ 老版本）：反射修改 CraftPlayer/NMS GameProfile 的 properties。 */
    private boolean tryApplyGameProfile(Player player, String value, String signature) {
        try {
            Object gameProfile = findGameProfile(player);
            if (gameProfile == null) {
                return false;
            }
            Object properties = invokeNoArg(gameProfile.getClass(), gameProfile, "getProperties");
            if (properties == null) {
                return false;
            }
            Method removeAll = findMethod(properties.getClass(), "removeAll", 1);
            if (removeAll != null) {
                removeAll.invoke(properties, "textures");
            }
            Class<?> propertyClass = Class.forName(PROPERTY_CLASS);
            Object property = createProperty(propertyClass, value, signature);
            if (property == null) {
                return false;
            }
            Method put = findMethod(properties.getClass(), "put", 2);
            if (put == null) {
                return false;
            }
            put.invoke(properties, "textures", property);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Object findGameProfile(Player player) {
        try {
            Object fromMethod = invokeNoArg(player.getClass(), player, "getProfile");
            if (isGameProfile(fromMethod)) {
                return fromMethod;
            }
            Object handle = invokeNoArg(player.getClass(), player, "getHandle");
            if (handle == null) {
                return null;
            }
            for (Class<?> type = handle.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if (method.getParameterCount() == 0 && method.getReturnType().getName().equals(GAME_PROFILE_CLASS)) {
                        try {
                            method.setAccessible(true);
                            Object value = method.invoke(handle);
                            if (isGameProfile(value)) {
                                return value;
                            }
                        } catch (Throwable ignored) {
                            // keep searching
                        }
                    }
                }
                for (Field field : type.getDeclaredFields()) {
                    if (field.getType().getName().equals(GAME_PROFILE_CLASS)) {
                        try {
                            field.setAccessible(true);
                            Object value = field.get(handle);
                            if (isGameProfile(value)) {
                                return value;
                            }
                        } catch (Throwable ignored) {
                            // keep searching
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return null;
    }

    private static boolean isGameProfile(Object value) {
        return value != null && value.getClass().getName().equals(GAME_PROFILE_CLASS);
    }

    private static Object createProperty(Class<?> propertyClass, String value, String signature) {
        boolean hasSignature = signature != null && !signature.isEmpty();
        for (Constructor<?> constructor : propertyClass.getConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            try {
                if (hasSignature && types.length == 3
                        && types[0] == String.class && types[1] == String.class && types[2] == String.class) {
                    return constructor.newInstance("textures", value, signature);
                }
                if (!hasSignature && types.length == 2
                        && types[0] == String.class && types[1] == String.class) {
                    return constructor.newInstance("textures", value);
                }
            } catch (Throwable ignored) {
                // try next constructor
            }
        }
        return null;
    }

    private static Object invokeNoArg(Class<?> type, Object target, String name) {
        Method method = findMethod(type, name, 0);
        if (method == null) {
            return null;
        }
        try {
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String name, int parameterCount) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                    try {
                        method.setAccessible(true);
                    } catch (Throwable ignored) {
                        // public method may still be invocable
                    }
                    return method;
                }
            }
        }
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                return method;
            }
        }
        return null;
    }
}
