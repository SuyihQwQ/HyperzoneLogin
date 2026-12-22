Auth Floodgate 模块 (`hzl-auth-floodgate`)
=========================================

用途
----
- 识别由 Floodgate 接入的 Bedrock 玩家。
- 在主插件的初始 `GameProfile` 校验阶段，通过 Floodgate API 对匹配玩家放行，避免被核心 remap 前缀校验误拦截。
- 将 Floodgate 视为独立可信认证渠道，在登录阶段的 `LoginHandleRequestEvent` 中同步完成 Floodgate 校验并提交 Floodgate 凭证。

运行时行为
----------
- 依赖主插件 `hyperzonelogin` 提供 API。
- 仅在代理已安装 `floodgate` 插件时注册模块；若未安装，则自动跳过，不启用任何相关监听。
- 单文件版中也支持内置加载：若 `core.toml` 中 `authFloodgate=true` 且检测到 `floodgate`，则会自动启用内置版本。
- 模块会在数据目录生成 `auth-floodgate.toml`；其中 `stripUsernamePrefix=true` 默认开启，用于自动去除 Floodgate API 当前配置的玩家名前缀。
- `passFloodgateUuidToProfileResolve=true` 默认开启；若关闭，则在 `canCreate(...)` / `create(...)` 时不透传 Floodgate 原始 UUID，而是改传 `null`。
- 模块在 `OpenStartAuthEvent` / `VerifyInitialGameProfileEvent` 阶段识别 Floodgate 玩家、按需创建登录期 `HyperZonePlayer` 并记录 Floodgate 会话（含 XUID、Floodgate UUID 与名称）。
- 后续不会尝试把 Floodgate 解释成 HZL 的在线/离线模式，而是始终按独立 `floodgate` 渠道提交可信凭证。
- 若当前名称/身份与已有档案冲突（无法自动建档且未命中自动绑定），模块会提交未绑定凭证并保留会话，让玩家按提示使用 `/rename [新注册名]` 或 `/bindcode use [绑定码]`；不会再出现“提示绑定/改名但实际没有可用凭证”的情况。
- 阻塞认证回落等待区后的自动重派发不会重复执行 Floodgate 完成流程；`/rename` 与 `/hzl re` 的显式重试会重新执行，并读取会话中由 `/rename` 更新的注册名。
- 既有 XUID 绑定与游戏身份所属档案冲突时，拒绝自动合并并提示联系管理员；其他无法完成的失败会断开并给出提示。
- 登录方式：Floodgate 凭证默认标记为“国际基岩版”；当 GeyserNetease（GN，当前同步 1.13.5，需 Geyser 2.12.2 / 网易协议 898）扩展在登录完成后发送 `hzl:client-type=netease` 插件消息时，核心会将该玩家标记为“网易基岩版”（供进服广播等展示）。
- 皮肤：模块订阅 Floodgate 2.2.5 的 `SkinApplyEvent`，并兜底读取 FloodgatePlayer 的 `skin_uploaded` 属性；将 Bedrock 皮肤写入代理玩家档案的 `textures` 属性，并以 `ProfileAuthenticatedEvent(entryId=floodgate)` 送入 `profile-skin` 管线（缓存/注入/晚到广播）。已绑定 Java 账号（linked）的玩家默认保留 Java 皮肤。
- 依赖 Floodgate API `2.2.5-SNAPSHOT`（事件总线与 `SkinApplyEvent`）；运行环境需 Floodgate 2.2.5-SNAPSHOT。


解绑行为
--------
- 玩家执行 `/unbind` 时，仅删除当前 XUID 在 `floodgate_auth` 中的绑定并断开连接，不删除 HZL User / InGameProfile / 其他渠道绑定。
- 解绑成功后会记录 30 分钟的自动绑定抑制（内存态，重启后清空）：期间重新登录即使 Floodgate UUID 仍属于原档案，也不会被 `auto-bind-linked-uuid` 自动挂回原 User，便于玩家进入等待区后通过 `/bindcode use [绑定码]` 绑定到目标档案或 `/rename` 新建档案。
- 通过 `/bindcode use` 绑定成功或重新建档成功后，抑制标记会自动清除。
