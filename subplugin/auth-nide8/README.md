# auth-nide8 — MC统一通行证（Nide8Auth / Yggdrasil）认证模块

本模块是 HyperZoneLogin 的独立登录方式模块：适配 **MC统一通行证（Nide8Auth）**。

Nide8Auth 在客户端侧通过 Java agent 改写 Mojang/Yggdrasil API 地址；对服务端验证来说，它本质仍是
一个 Yggdrasil 的 `sessionserver/session/minecraft/hasJoined` GET 接口。本模块用独立的 `NIDE8`
登录方式 / 渠道（`nide8:<entryId>`）接入 HZL。

## 与 auth-yggd 的关系（半合入）

当前实现为“**单独模块，但依赖 auth-yggd 模块认证**”：

- 本模块只负责加载 Nide8 配置、生成 hasJoined URL，并把入口注册到 auth-yggd 的
  `YggdrasilExternalEntryRegistry`；
- 实际验证、Entry 表（`entry_nide8`）、凭证/绑定、提示消息、`/rename`、`/bindcode`、解绑等
  全部复用 auth-yggd 流程；
- Nide8 入口在 auth-yggd 自带入口（mojang / littleskin / 等）**之后**尝试；自带入口成功时
  不会启动 Nide8，也不会有第二个认证提示/失败消息；
- 启动/加载顺序上，`hzl-auth-nide8` 依赖 `hzl-auth-yggd`；如果 `core.toml` 关闭 `auth-yggd`，
  `auth-nide8` 也会被跳过；
- `auth-yggd.toml` 的 `first-batch-fallback`、`total-timeout` 控制整体验证节奏；
  `auth-nide8.toml` 保留用于兼容旧配置（debug 等字段）。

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
- 入口表：`entry_nide8`（由 auth-yggd 的 EntryTableManager 创建，与旧版兼容）
- 支持 `pass-nide8-uuid-to-profile-resolve`、`timeout`、`retry`、`retry-delay`、`proxy`、
  `backend-attempt-list` 等入口配置
- `UserMergeHandler` 与 `ProfileRegistrationMethodResolver` 由 auth-yggd 统一处理，
  外部入口元数据标记为 NIDE8 登录方式
- 支持 `/rename`、`/bindcode use`、`/unbind` 等核心流程（走 auth-yggd 凭证流程）
