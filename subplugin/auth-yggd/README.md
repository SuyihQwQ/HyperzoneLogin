
Auth Yggdrasil 模块 (hzl-auth-yggd)
=================================

目的
----
本模块为 HyperZoneLogin 提供基于 Yggdrasil（Mojang 风格）在线验证的子模块能力：
- 通过配置的多个 Yggdrasil Entry 向第三方或官方服务发起并发验证请求；
- 在验证成功时可将 Entry 记录与本地 profile 绑定，实现一层登录/注册自动化流程；
- 提供配置管理、Entry 表管理与并发验证的实现细节。

集成与运行时行为（*不包含构建步骤*）
----------------------------------
- 将模块的 jar 放入 Velocity `plugins/` 文件夹并确保主插件 `hyperzonelogin` 已加载。
- 本模块在启动时会检测主插件并调用 `HyperZoneLoginMain.getInstance().registerModule(YggdrasilSubModule())` 完成注册；若主插件尚不可用，会记录警告并等待主插件就绪。

主要技术细节
-------------
- 配置管理：
  - `EntryConfigManager` 从数据目录的 `auth-yggd/` 子目录读取所有 `.toml`（TOML）配置文件。首次运行会在 `auth-yggd/` 下创建示例与默认配置（例如 `mojang.toml`）。
  - 配置解析使用 Configurate（TOML）并通过 object mapping 映射到 `EntryConfig` 数据类。
- 表管理：
  - `EntryTableManager` 为每个配置的 Entry 动态注册并管理数据库表，支持创建/删除和监听 `TableSchemaEvent`。
- 验证流程：
  - `YggdrasilAuthModule` 负责发起并管理并发的验证请求，使用 Java HttpClient（超时配置）、协程（kotlinx.coroutines）做异步并发处理，并维护 per-player 的临时状态（authResults、inFlightAuthJobs 等）。
  - 验证分两批：第一批优先查询数据库中已有的 Entry 记录并向这些 Entry 发起请求；若未命中或失败，再向所有配置的 Entry 并发请求。成功后会回调当前等待区玩家上下文并可能创建/绑定 profile。
  - 每个 `auth-yggd/*.toml` 都可以单独配置 `yggdrasil.passYggdrasilUuidToProfileResolve`；默认 `true`，表示在 `canCreate(...)` / `create(...)` 时透传远端可信 UUID，关闭后改传 `null`，由核心侧回退到本地 remap UUID。
- 支持外部 Yggdrasil 兼容入口（`YggdrasilExternalEntryRegistry`）：其他模块（如 `auth-nide8`）可注册额外入口，自带入口之后尝试；条目顺序、提示消息和 Entry 表仍由本模块统一管理，避免多个认证模块各自 claim 造成重复提示。
  - 多入口时，第一批次（其他入口）失败不再向玩家发送中间提示，仅写入调试日志；失败原因对玩家只显示中文原因与下一步建议，不显示 HTTP 状态码、异常信息等英文技术细节。
  - 阻塞认证失败回落到等待区后的自动重派发（`onAuthServerJoined`）会跳过本次会话已做过的 Yggdrasil 验证，避免重复提示和“先通过、后失败”的矛盾结果；`/hzl re`、`/rename` 触发的显式重试仍会重新验证。
  - 认证通过但当前名称/身份无法建档时，模块会提交未绑定凭证（`VERIFIED_UNBOUND`），玩家可继续使用 `/rename` 或 `/bindcode use`。
  - 登录方式展示：凭证会携带命中的 Yggdrasil 入口信息——官方入口（id 为 `mojang` 或验证 URL 为 `*.mojang.com`）显示“正版”；其他皮肤站入口显示入口配置的 `name`（不是 `id`）。

配置文件位置 & 行为
------------------
- 数据目录下的 `auth-yggd/`：放置每个 Entry 的配置文件（例如 `mojang.toml`）。
- `auth-yggd/example/`：示例配置不会被加载，作为模板保留。
- 在首次创建 `mojang.toml` 时，默认会写入 Mojang 官方 session URL（用于默认验证）。
- `auth-yggd/*.toml` 中的 `yggdrasil.passYggdrasilUuidToProfileResolve` 为逐 Entry 生效：你可以只对某些正版源透传 UUID，而让另一些源关闭透传。

命令与权限
-----------
模块本身不直接注册玩家命令（Yggdrasil 通过事件/监听器驱动）。常用管理命令（如 reload 或迁移）通常由主插件或其它子模块提供。

注意事项
---------
- 若需要添加自定义 Entry，请将自定义 `.toml` 放入 `auth-yggd/`（非 example），模块会在下次加载/重载时读取并注册相应 Entry 表与事件。
- 并发验证受全局超时与单个请求超时约束（在 `YggdrasilAuthModule` 中可看到相关实现）。
- 请审查你配置的第三方 Yggdrasil 服务的 URL 模板，确保 `{username}`、`{serverId}` 等占位符正确替换。

开发者提示
-----------
- 若要扩展验证器（比如支持自定义认证协议），可以实现新的 `AuthenticationRequest` 并将其加入 `ConcurrentAuthenticationManager` 的请求列表。


解绑行为
--------
- 玩家执行 `/unbind` 时，仅删除当前入口（entry）在当前 UUID 下的绑定并断开连接，不删除 HZL User / InGameProfile / 其他入口绑定。
- 解绑成功后会记录 30 分钟的内存态抑制标记：期间重新登录不会通过 `linkGroups` 按同 UUID 自动挂回组内其他入口的原 User，便于玩家进入等待区后使用 `/bindcode use [绑定码]` 绑定到目标档案或 `/rename` 新建档案。
- 绑定/建档成功后抑制标记会自动清除；服务重启也会清空该内存态标记。
