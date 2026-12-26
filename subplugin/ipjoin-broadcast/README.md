IpJoinBroadcast 模块 (`hzl-ipjoin-broadcast`)
=============================================

用途
----
- 把原独立插件 `ipjoin-broadcast` 的“进服 IP 归属地广播”能力内置为 HZL 独立子模块。
- 玩家通过认证并**进入游戏区**时，异步查询其 IP 归属地，并向游戏区玩家广播一条消息。
- 同时提供内置模块（monolith）与独立插件 jar（`hzl-ipjoin-broadcast`）两种加载方式。

运行时行为
----------
- 触发时机：监听 HZL 的 `GameAreaEnterEvent`（进入游戏区提示事件），不会在等待区触发；同一连接按 UUID 去重，断线后清理，重连会重新广播。
- 广播对象：仅已 attach 的游戏区玩家（不会向等待区/配置阶段玩家直接写聊天包）。
- IP 来源：`Player.getRemoteAddress()` 的地址（即代理看到的玩家 IP；Geyser/Floodgate 场景下取决于转发配置）。
- 查询：固定请求 `https://uapis.cn/api/v1/network/ipinfo?ip={ip}`，连接/读取超时固定 3 秒；在独立守护线程池中异步执行，不阻塞事件循环。
- 缓存：成功结果按 IP 缓存 `cache.ttl-seconds` 秒（默认 86400）；`0` 不缓存；失败结果不缓存。
- 归属地格式化：按 `location.format` 与 `location.fields`（占位符 → JSON 字段路径，点号分隔）拼接，折叠空白；结果为空视为失败。
- 失败/无 IP：后台记录 warning，广播中 `<location>`（及无 IP 时的 `<ip>`）使用本地化“未知/Unknown”。
- 玩家可见广播文案位于 `messages/ipjoin-broadcast/{zh_cn,en_us}.toml`（MiniMessage，占位符 `<player>`/`<ip>`/`<location>`/`<login-method>`/`<bound-registration>`），按接收者语言逐个渲染。
- 登录方式展示（`<login-method>`）：Yggdrasil 官方入口显示“正版”，第三方皮肤站显示入口配置的 `name`（不是 `id`）；Floodgate 显示“国际基岩版 / 网易基岩版”（网易版由 GeyserNetease 发送 `hzl:client-type=netease` 插件消息标记）；离线认证显示“离线登录”；未知时显示“未知”。
- 默认广播模板已加入 `登录方式：<login-method>`；升级时需覆盖 `messages/ipjoin-broadcast/*.toml` 以补齐 `login-method-*` 键。
- 绑定登录补充（2026-12-26）：当玩家本次登录方式与档案注册方式不同（例如皮肤站登录绑定到正版注册档案）时，模板中的 `<bound-registration>` 会渲染为“档案注册方式：<profile-registration-method>”；非绑定登录渲染为空。新增消息键 `bound-registration`，升级需覆盖 `messages/ipjoin-broadcast/*.toml` 并在 `broadcast` 模板中加入 `<bound-registration>`。

配置
----
数据目录下的 `ipjoin-broadcast.toml`（首次启用模块时生成）：

```toml
[cache]
ttl-seconds = 86400

[location]
format = "{region}"

[location.fields]
region = "region"
```

- 模块开关：`core.toml` 的 `modules.ipjoin-broadcast`（默认 `true`）。关闭后内置模块不加载、独立插件也不注册。
- 修改配置后执行 `/hzl reload`：会刷新配置并清空内存中的归属地缓存。
- 注释翻译位于 `config-comments/ipjoin-broadcast/{zh_cn,en_us}.toml`。
- 注意：`location.fields` 是自由映射表；如自行增删字段，请直接编辑 `ipjoin-broadcast.toml` 后执行 `/hzl reload`，不要执行 `/hzl config regenerate`（其 schema 校验按默认 `region` 字段处理，可能把自定义字段判为多余键并清理）。

从原独立插件迁移
----------------
1. 删除 Velocity `plugins/` 下的 `ipjoin-broadcast-velocity-*.jar`（如使用内置模块，也无需再放独立版）。
2. 将原 `plugins/ipjoin-broadcast/config.toml` 的 `[cache]` 与 `[location]` 段复制到 `plugins/hyperzonelogin/ipjoin-broadcast.toml`（`[messages]` 段不再使用）。
3. 原 `[messages].broadcast` 模板改写为 MiniMessage 并放入 `plugins/hyperzonelogin/messages/ipjoin-broadcast/zh_cn.toml` 的 `broadcast` 键（新模板请加入 `<login-method>` 占位符）；默认已内置含登录方式的文案。
4. 如使用网易基岩版，需要同时更新 GeyserNeteaseExtension（当前同步 1.15.1，适配 Geyser 2.12.2 / 网易协议 898，发送 `hzl:client-type` 标记）。
5. 重启或 `/hzl reload`。

与独立版的差异
--------------
- 触发点从“首次 `ServerConnectedEvent`”改为“进入游戏区（`GameAreaEnterEvent`）”，避免在 HZL 等待区/认证服阶段误广播。
- 只广播给游戏区玩家；等待区玩家不会收到。
- 广播文案改为 HZL 统一 i18n（MiniMessage、双 locale），不再使用配置里的 `&` 颜色代码。
- 支持 `/hzl reload` 热更新（配置与缓存）；独立版仅启动时读取配置。

注意
----
- 该模块会向第三方接口 `uapis.cn` 发送玩家 IP；如不需要，请将 `core.toml` 的 `modules.ipjoin-broadcast` 设为 `false`。
- `GameAreaEnterEvent` 是提示性事件（不保证严格唯一/完整）；本模块按连接去重，但若玩家进入游戏区事件未触发则不会广播。
