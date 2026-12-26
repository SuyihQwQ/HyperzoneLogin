# Profile Skin 模块

`profile-skin` 是 `HyperZoneLogin` 的独立子模块，用于在档案替换链路中修复与应用玩家皮肤属性。

## 功能

- 在 `auth-yggd` 成功认证后抛出 `ProfileSkinPreprocessEvent`
- 从上游 `GameProfile` 提取 `textures` / 皮肤源 URL / 模型
- 优先缓存上游已签名的皮肤数据
- 当上游只有未签名 `textures` 且可解析出 `skinUrl` 时，参考 `ref/SkinsRestorer/shared/src/main/java/net/skinsrestorer/shared/connections/MineSkinAPIImpl.java` 的 MineSkin 处理思路进行修复
- 当 MineSkin 的 URL 模式无法直接读取源图（例如返回 `invalid_image` / `Invalid image file size: undefined`）时，可自动退回上传模式重试
- 解析 MineSkin 恢复结果时兼容旧版 `data.texture` 与 SkinsRestorer 当前使用的 `skin.texture.data` 成功响应结构，并强制要求 `value` 与 `signature` 同时存在
- 预处理阶段将皮肤数据缓存到 `skin_cache`，并在 profile 绑定完成后写入 `skin_profile`
- 在 `ProfileSkinPreprocessEvent` 阶段记录最近一次可用的 self `textures`，并在连接可写时直接补发一次 self `ADD_PLAYER`
- 当上游初始 `textures` 缺失或不可用于补发时，若玩家已经绑定 `profile`，则回退到该 `profile` 的缓存皮肤继续补发 self `ADD_PLAYER`
- 在 `PlayerFinishConfigurationEvent` 后根据最近缓存的 self `textures` 再 replay 一次 self `ADD_PLAYER`，避免 vanilla 客户端切换 configuration 生命周期后丢失自己的皮肤资料
- 监听 `ServerLoginSuccessEvent`，把登录成功包 UUID 改写职责从核心转移到皮肤修复模块
- 在 `ToBackendPacketReplacer` 与 `GameProfileRequestEvent` 的最终替换阶段，通过 `ProfilePropertiesApplyEvent` 将缓存后的 `textures` 注入最终档案
- 支持 Floodgate/Bedrock 皮肤（`entryId=floodgate`）：默认按受信任上游签名纹理处理（不调用 MineSkin 修复），写入 `skin_cache` 与内存缓存；玩家已进入游戏区时通过 `UpsertPlayerInfoPacket` / `LegacyPlayerListItemPacket` 向在线玩家广播刷新
- 网易基岩皮肤：GeyserNetease（当前同步 1.15.1，需 Geyser 2.12.2 / 网易协议 898）在登录完成后通过 `hzl:skin` 自定义负载发送 64×64 PNG（Floodgate Global API 不接受网易登录链，无法走 SkinApplyEvent）。`NetEaseSkinChannelHandler` 接收后由 `ProfileSkinService.acceptRawBedrockSkinAsync` 调用 HZL 自己的 MineSkin `restoreUploaded` 生成 signed textures，走同一缓存/晚到广播链路
- 晚到/原始皮肤广播范围（2026-12-26）：`profile-skin.toml` 新增 `broadcast-scope`，默认 `same-server`（仅发给与目标玩家当前同一后端的在线玩家，避免按后端隔离 Tab 的服务器把基岩版玩家显示到其他后端）；全局 Tab 服务器可设为 `all`。目标尚未连上后端时先写入代理档案并保留 pending，进入游戏区后补发。
- 皮肤应用时序（2026-12-22）：`ProfileSkinReadinessRegistry` 跟踪 `hzl:skin` RECEIVED/COMPLETED/FAILED，核心放行前按状态等待（未收到 1.2s 宽限、收到后等 MineSkin 最长 6s、失败立即放行；普通 Floodgate 2s，绑定不同 UUID 仅 500ms 宽限）；晚到/原始皮肤广播带 500/1500/3000/5000ms 重试与 `GameAreaEnterEvent`/`PlayerFinishConfigurationEvent` 触发，`ProfileSkinSelfReplayService.replaySelf` 补本人回放；`MineSkinClient` 对 408/429/5xx/IOException 自动重试一次（Retry-After/rateLimit.delay，500–3000ms）
- 核心 `ProfilePropertiesApplySupport` 会合并代理玩家档案上已有的 `properties`（如 Floodgate 写入的 `textures`），避免重建档案时丢失
- self replay / 晚到广播构造玩家列表包时使用核心 `PlayerGameModeTracker` 记录的真实 gameMode（配置完成 replay 延迟 100ms，等待目标服 JoinGame/PlayerInfo），避免 `ADD_PLAYER` 默认 gameMode=0 覆盖旁观模式导致无法穿墙

## 配置文件

模块启动后会在主插件数据目录下生成：

- `profile-skin.toml`

主要配置项：

- `enabled`：是否启用模块
- `preferUpstreamSignedTextures`：是否优先使用并缓存上游已签名 `textures`
- `restoreUnsignedTextures`：遇到未签名 `textures` 时是否尝试修复
- `mineSkin.method`：`URL` 或 `UPLOAD`
- `mineSkin.retryUploadOnUrlReadFailure`：URL 模式遇到 MineSkin 远端读图失败时，是否自动改走上传模式
- `proxy.type`：`DIRECT`（直连）/ `HTTP` / `SOCKS`，字段语义与 `auth-yggd` 的 entry 级代理配置一致
- `proxy.hostname` / `proxy.port`：代理服务器地址与端口
- `proxy.username` / `proxy.password`：代理鉴权凭据，留空则不鉴权

`proxy` 段落作用于模块的全部出网请求：MineSkin 的 URL / 上传调用，以及皮肤原图下载。

```hocon
proxy {
    type=DIRECT
    hostname="127.0.0.1"
    port=1080
    username=""
    password=""
}
```

说明：`DIRECT` 会显式直连，不受 JVM `http.proxyHost` 等系统属性影响；`HTTP` 代理鉴权作用域仅限本模块的 HttpClient，而 SOCKS5 鉴权在配置了用户名时会安装全局默认鉴权器并保留原有实例兜底。

说明：self replay 能力仍受核心 `misc.enableReplaceGameProfile` 开关约束；只有开启档案替换时，模块才会向客户端补发 self `ADD_PLAYER`。

## 与 SkinsRestorer 的对比

- 当前 `ref/SkinsRestorer` 源码里的 MineSkin 入口是 `/v2/generate`，成功响应会把 `skin.texture.data.value` 与 `skin.texture.data.signature` 直接组装成必须带签名的 `SkinProperty`
- `profile-skin` 原先上传/URL 恢复逻辑使用的是旧版 `generate/url` 与 `generate/upload` 返回结构 `data.texture`，并允许把缺失 `signature` 的结果解析为 `ProfileSkinTextures`
- 现已对齐为：MineSkin 恢复结果必须包含非空 `signature` 才能进入缓存，同时兼容两种响应结构，避免把无法注入到 Velocity 的半残 `textures` 持久化
- 相关第三方参考与改编说明见根目录 `THIRD_PARTY_NOTICES.md` 中的 `SkinsRestorer` 条目

## API 事件

### `ProfileSkinPreprocessEvent`

认证成功后由 `auth-yggd` 抛出，供其他模块自定义预处理：

- `hyperZonePlayer`
- `authenticatedProfile`
- `entryId`
- `serverUrl`
- 可写字段：`source`、`textures`

### `ProfilePropertiesApplyEvent`

在最终构造转发给后端的 `GameProfile` 时抛出：

- `hyperZonePlayer`
- `baseProfile`
- `properties` - 可变的 `MutableList<GameProfile.Property>`，各功能模块可自由操作

该事件不再特定于皮肤。核心模块只负责触发事件和构造最终档案，
各功能模块（如 profile-skin）根据自己的需求操作 properties 列表。

### `ServerLoginSuccessEvent`

在代理层即将向客户端写出登录成功包时抛出：

- `hyperZonePlayer`
- `currentUuid`
- `currentUsername`
- `currentProperties`
- 可写字段：`rewritePacket`、`uuid`、`username`、`properties`

该事件与 `ServerLoginSuccessPacket` 对齐。登录成功包的最终身份由核心根据发送时机决定：

- attach 之前发送（等待区桥接流程）：使用 `loginIdentity`；
- attach 之后发送（阻塞认证流程）：使用活动 InGameProfile。

核心会把最终实际写出的 uuid/name（包含事件监听器改写后的值）记录到 `HyperZonePlayer.loginSuccessIdentity`。`profile-skin` 的 self skin replay / tab `ADD_PLAYER` 必须复用该身份，不能直接实时读取 `activeInGameProfile`：桥接流程发 success 时还没有 IGP，且 attach 后活动身份仍可能变化，而客户端本次连接的 uuid/name 已由第一次 success 固定。模块也不再自行把登录成功包改回 `loginIdentity`。

### `HyperZonePlayerProfileAttachedEvent`

当 `HyperZonePlayer` 成功 attach 到正式 `Profile` 后抛出：

- `hyperZonePlayer`
- `profile`

`profile-skin` 会在此时把预处理阶段暂存的皮肤结果关联到 `skin_profile`，从而解决“预处理早于 attach”导致的时序问题。

## 数据表

默认表名：

- `${tablePrefix}skin_cache`
- `${tablePrefix}skin_profile`

`skin_cache` 主要字段：

- `id`
- `source_hash`
- `source_cache_eligible`
- `skin_url`
- `skin_model`
- `texture_value`
- `texture_signature`
- `updated_at`

`skin_profile` 主要字段：

- `profile_id`
- `skin_id`
- `updated_at`

说明：

- `skin_cache` 只存皮肤本体，不再直接存 `profile_id`
- `skin_profile` 只负责 `profile -> skin` 关联
- `source_hash = SHA-256(originalSkinUrl|model)` 继续用于同源复用缓存判断

## 接入链路

1. 玩家在 `auth-yggd` 完成认证
2. `YggdrasilAuthModule` 保存初始 `GameProfile` 到 `HyperZonePlayer`
3. `YggdrasilAuthModule` 抛出 `ProfileSkinPreprocessEvent`
4. `profile-skin` 模块完成提取 / 修复 / `skin_cache` 缓存，并尝试立即补发一次 self `ADD_PLAYER`
5. 核心完成 `HyperZonePlayer -> Profile` attach 后抛出 `HyperZonePlayerProfileAttachedEvent`
6. `profile-skin` 将预处理得到的 `skinId` 写入 `skin_profile`
7. 客户端完成 configuration 后，`profile-skin` 再 replay 一次 self `ADD_PLAYER`
8. 核心在写出登录成功包前抛出 `ServerLoginSuccessEvent`
9. `profile-skin` 请求把登录成功包 UUID 改为 `clientOriginalUUID`
10. `ToBackendPacketReplacer` 与核心最终替换链路抛出 `ProfilePropertiesApplyEvent`
11. 模块先查 `skin_profile`，再回到 `skin_cache` 取回 `textures` 并注入到 properties 列表

