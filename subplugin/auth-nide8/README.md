# auth-nide8 — MC统一通行证（Nide8Auth / Yggdrasil）认证模块

本模块是 HyperZoneLogin 的独立登录方式模块：适配 **MC统一通行证（Nide8Auth）**。

Nide8Auth 在客户端侧通过 Java agent 改写 Mojang/Yggdrasil API 地址；对服务端验证来说，它本质仍是
一个 Yggdrasil 的 `sessionserver/session/minecraft/hasJoined` GET 接口。本模块用独立的 `NIDE8`
登录方式 / 渠道（`nide8:<entryId>`）接入 HZL，与 `auth-yggd` 分开配置、分开建表、分开显示。

## 配置

配置文件：
- `auth-nide8.toml`：模块配置（`debug`、`total-timeout`）
- `auth-nide8/nide8.toml`：入口配置（首次启动自动生成 `nide8.toml`）

在 `auth-nide8/nide8.toml` 的 `[nide8]` 填入 Nide8Auth 使用的 32 位服务器 ID 即可：

```toml
id = "nide8"
name = "MC统一通行证"

[nide8]
server-id = "0123456789abcdef0123456789abcdef"  # 32 位 Nide8Auth server id
# api-root = ""                                  # 可选，留空使用 https://auth.mc-user.com:233/<server-id>/
pass-nide8-uuid-to-profile-resolve = true
timeout = 10000
retry = 0
retry-delay = 0
```

填写 `server-id` 后模块自动生成：

```
{api-root}/sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}
```

如果该服务不是官方 `auth.mc-user.com:233`，可用 `api-root` 覆盖（不需要写 `sessionserver/...` 后缀）。
`hasJoined` URL 由模块内部自动生成，不再在配置文件中暴露 `url` 字段。

## 登录方式

- 渠道 ID：`nide8:<entryId>`（默认入口 id=`nide8` -> `nide8:nide8`）
- `HyperZoneLoginMethodKind.NIDE8`
- 入口表：`entry_nide8`（与 auth-yggd 的 entry 表独立的同结构表）
- 支持 `pass-uuid`、`timeout`、`retry`、`retry-delay`、`proxy`、`backend-attempt-list` 等与
  `auth-yggd` 相同的入口配置
- 支持 `UserMergeHandler`（`auth-nide8`）与 `ProfileRegistrationMethodResolver`（NIDE8 登录方式）
- 支持 `/rename`、`/bindcode use`、`/unbind` 等核心流程（使用 Nide8 独立凭证）
