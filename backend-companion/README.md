# HyperZoneLogin backend companion (`hzl-backend-companion`)

Bukkit 后端配合插件（Spigot / Paper 通用）：接收代理端发来的 `hzl:backend-skin` 插件消息，在 HZL 的
皮肤晚到刷新时更新后端 Player 的 GameProfile / `textures` property，让后端侧插件（皮肤渲染、计分板、Tab 等）
也看到最新皮肤。

## 为什么需要

`legacy` / `bungeeguard` 的 player-info forwarding 只在连接后端的 Handshake 里发送一次
`host\0ip\0uuid\0properties-json`；晚到的皮肤（Floodgate / 网易 `hzl:skin` / 异步 MineSkin）
更新代理玩家档案与客户端 Tab 后，后端保存的 GameProfile 不会自动更新。安装本插件即可由
HZL 代理消息直接刷新后端 Profile，无需玩家重连。

`modern` 模式同样可以安装（HZL 的晚到皮肤广播会一并发送后端同步消息，幂等）。

## 安装

1. 把 `hzl-backend-companion-<version>.jar` 放进认证后端（Spigot / Paper）的 `plugins/`；
2. 重启后端；日志出现 `HyperZoneLogin backend companion enabled (channel=hzl:backend-skin)` 即可；
3. 代理端无需额外配置，新版 HZL 的 `profile-skin` 模块会自动发送该频道消息（没有本插件时会被忽略）。

## 消息协议

频道：`hzl:backend-skin`，代理 -> 后端。

```
byte  protocol version = 1
UTF   player UUID
UTF   player name
UTF   textures value (Base64)
UTF   textures signature (空字符串表示无签名)
```

收到后插件优先走 Paper 的 PlayerProfile API（反射），否则回退到 CraftPlayer/NMS GameProfile 反射，
替换其 `textures` property。版本号不匹配或 UUID 不匹配的消息会忽略。

## 说明

- 仅影响后端侧 PlayerProfile；普通客户端的皮肤显示仍由 HZL 代理侧玩家列表广播（`UpsertPlayerInfo` /
  `LegacyPlayerListItemPacket`）负责，两者互不替代；
- 仅依赖标准 Bukkit API + 反射，无 `api-version` 限制；编译目标 Java 8（class major 52），兼容 Spigot/Paper 1.8+ 老版本服务端；
- 若使用 `modern` 转发，登录时皮肤已经随转发数据下发；本插件只补充晚到更新。
