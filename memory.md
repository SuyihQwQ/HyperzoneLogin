# HyperZoneLogin 项目记忆（持久记忆文件）

> 记录 HyperZoneLogin 的**结构、运行逻辑、数据模型、模块速查与开发约束**，供后续开发与编码代理快速进入状态。
> 配套：[AGENT.MD](AGENT.MD)（**强制工程规范**）；[AGENT.DETAIL.md](AGENT.DETAIL.md)（**详细附录**：逐模块源码考古、配置项、潜在 bug 与文档漂移清单；需要深入某模块时再读）。
> 基线：`master @ 49d6f79`（2026-12-15）静态阅读；2026-12-16 完成风险修复、新增 Raknetify2 兼容模块、配置/消息/注释资源迁移为 TOML（旧 `.conf` 自动迁移）；2026-12-17 删除内置 `backend-hzlimbo`，改为内嵌 NanoLimbo 1.16.0（`backend-nanolimbo`，支持 1.7～26.4，含 1.13～最新）；2026-12-20 修复阻塞回落等待区重复验证/登录阶段英文提示/Floodgate 建档冲突无凭证，并将独立插件 `ipjoin-broadcast` 内置为子模块（monolith 现含 11 个内置模块）；同日新增登录方式展示与 GN 协作标记（`hzl:client-type`）、Floodgate/Bedrock 皮肤方案 A+B（Floodgate API 2.2.5-SNAPSHOT、保留 textures、SkinApplyEvent/skin_uploaded 接入 profile-skin、晚到广播、outpre 皮肤等待）；随后修复 `/bindcode use` 等待区绑定后客户端登录身份与活动 IGP 不一致导致的 tab 同名双条目与旁观无法穿墙（预解析已绑定档案身份 + 身份不一致时重连 + 游戏模式跟踪，避免皮肤玩家列表包把旁观 gameMode 覆盖为 0），全量测试 359 tests / 0 failed（`./gradlew test spotlessCheck`）；2026-12-21 选择性合并上游 `HyperZoneLogin/HyperzoneLogin` 的 26.4 兼容提交（`6bbe677`：Velocity 4.4.1、X25519 登录密钥交换、ApplyOptions/延迟压缩、LoginSuccess options、Paper 26.4 codec 工具、`@HZL-COMPAT[26.4]` 文档与 AGENT.MD §14），跳过上游 `backend-hzlimbo` 的 26.4 协议/资源改动（本 fork 已用内嵌 NanoLimbo 1.16.0，原生支持 26.4）与 `58d080b` 去 NanoLimbo 注释；2026-12-22 继续优化皮肤应用：新增 API `ProfileSkinReadinessRegistry`（`hzl:skin` 收到/完成/失败状态）；`OutPreVServerAuth.runWhenFloodgateSkinReady` 支持网易原始皮肤等待（未收到 1.2s 宽限、收到后等 MineSkin 最长 6s、失败立即放行；绑定不同 UUID 的 Floodgate 只等 500ms 宽限）；`ProfileSkinUpdateBroadcaster.broadcastSkinUpdate` 返回是否已写代理档案，`ProfileSkinService` 增加 500/1500/3000/5000ms 晚到广播重试与 `GameAreaEnterEvent`/`PlayerFinishConfigurationEvent`/`UserAttachedEvent` 触发，`ProfileSkinSelfReplayService.replaySelf` 晚到本人回放；`MineSkinClient` 对 408/429/5xx/IO 做一次重试（Retry-After/rateLimit.delay，500–3000ms）。全量测试 372 tests / 0 failed。2026-12-22 晚同步上游开放 PR：#60 outpre 放行配置切换 PLAY 包队列修复（`OutPreClientSessionHandler` 立即切出站 encoder + 配置切换队列，`VelocityConfigSwitchCompatibility*`）、#62 统一 `VelocityLoginCompatibilityProvider` 运行时探测（删除 official/ctd 分套 provider，启动 verify）、`/hzl config regenerate` 经 TOML 版 `MessageService.regenerateBundledLocales` 补齐缺失语言键（safe 并发槽位修复本 fork 已覆盖）；新增 `VelocityLoginCompatibilityProviderTest` 8 例、`OutPreClientReleaseToVelocityTest` 4 例、MessageService 1 例，全量 385 tests / 0 failed。2026-12-23 同步 GN 1.15.1（3,669,046 字节，SHA256 `30d79922…`，新增 `hzl-integration` 开关、`PlayerSkinPacket` ProtocolState 修复等）；新增 `floodgate-gn` 独立模块（从 `auth-floodgate` 拆出 GN 的 `hzl:client-type` / `hzl:backend-route` 客户端处理器）；后端尝试列表覆盖已分散到各登录方式自己的配置（auth-yggd 每个 entry 的 [backend-attempt-list]、auth-floodgate.toml、floodgate-gn.toml、auth-offline.toml 各自 enabled/servers 开关；默认 false 使用 Velocity 原生 try/attempt-connection-order）。全量测试 411 tests / 0 failed。2026-12-26 修复按后端隔离 Tab 时基岩版玩家跨后端显示：`profile-skin` 晚到/原始皮肤玩家列表广播默认改为 `broadcast-scope = "same-server"`（仅同一后端在线玩家；全局 Tab 可设 `all`），目标尚未连上后端时保留 pending 延迟到进入游戏区再发；`ProfileSkinUpdateBroadcaster.isDeliveryComplete` 区分“档案已写入”与“已投递”。2026-12-26 记录档案注册登录方式并改为按注册方式分流/广播：`User`/`hz_hzl_user` 新增 `registration_login_method_kind/detail/key`（自动迁移；历史档案通过模块 resolver 从绑定表按活动 IGP 推断并回填）；`createUser` 记录凭证登录方式与分流键；Floodgate 凭证携带会话最终登录方式（含 GN 网易标记），新建档案后 GN 标记可回写注册方式；`BackendAttemptListOverrideRegistry` 分流优先使用档案注册方式（历史档案回退当前登录方式）；`ipjoin-broadcast` 在绑定登录（当前方式≠注册方式）时通过 `<bound-registration>` 追加显示“档案注册方式”。2026-12-26 优化认证等待区提示：`enter-waiting-area` 改为通用安全/自动放行说明 + `<next-step>` 上下文片段，不再无条件弹绑定提示；`PlayerAreaLifecycleListener` 按进入场景选择 `waiting-area-next-*`（认证进行中/认证超时/认证失败/认证通过但未绑定/认证已完成），`BlockingInitialJoinSession` 超时回落标记 `AUTH_TIMEOUT`，`LoginManager.overVerifyInternal` 未绑定/冲突标记 `VERIFIED_UNBOUND`（失败回落不覆盖）；`chat.only-allowed-commands` 同步改为通用认证引导。2026-12-27 等待区认证服不再自动注册到 Velocity server 列表：`OutPreVServerAuth.init` 改用 `server.createRawRegisteredServer`（未配置同名 server 时）或复用用户手动配置的同名条目，避免出现在 `/server`/补全/玩家可见列表；ViaVersion 需手动在 velocity.toml servers 添加同名条目。2026-12-28 修复 <1.20.2 客户端不发 UUID 的离线识别：`ExtraUuidUtils.matchType(null)` 不再因 `zero=true` 判为离线，默认返回 `UNKNOWN`（按在线处理）；新增 `auth-offline.toml` → `[match.uuid-match] no-uuid = "online"|"offline"`（默认 online；旧离线客户端可用离线 Host 前缀或设 offline）；新增 `OfflineUUIDType.NO_UUID`；修复 `PCL2UUIDUtil.adjustUUIDForSkin_Match` 在尾部 `00000` 减一回绕时生成 `000-1` 的解析异常；新增 `OfflinePreLoginDetectionTest` 4 例。2026-12-28 修复 CTD 构建任务在 Unix 下直接执行 `gradlew` 因缺少可执行位失败的问题：`buildVelocityCtd` 改用 `bash gradlew` 启动独立 `--no-daemon` JVM；当前 CTD 变体 `:velocity:test -PvelocityCtd=true` 通过并已构建 `HZL-ctd/` 快照。2026-12-28 扩展客户端版本与转发模式：`NettyLoginSessionHandler` 用 `ProtocolVersion.isSupported` 放行 Velocity 全支持版本（1.7.2～26.4.1）；新增 `ForwardingModeSupport`（按官方/CTD 枚举名解析 `player-info-forwarding-mode`，CTD per-server forwarding mode 优先）并适配 `OutPreBackendBridge`/`OutPreBackendSessionHandler`/`LoginProfilePacketReplacer` 的 `LEGACY`/`BUNGEEGUARD` 握手转发（NanoLimbo 同步覆盖 infoForwarding 类型）；`VelocityConfig` 无全局配置项；插件 velocity-plugin.json 的 authors 全部改为 `SuyihQwQ`，README 加 fork maintainer。2026-12-29 明确不支持 `player-info-forwarding-mode=none`：`ForwardingMode` 移除 NONE，`validateForwardingConfiguration` 在启动时校验全局与 CTD 每服务器模式并拒绝 none/未知值；NanoLimbo override 也拒绝 none。2026-12-29 复查补充：修复 `<1.20.2` 等待区桥接释放时未把 active handler 切回 `InitialConnectSessionHandler` 的问题（旧 handler 会残留）；`ForwardingModeSupportTest` 补充 legacy Handshake 含皮肤 textures property 的测试；无其它阻断项。2026-12-29 新增 `backend-companion`（Bukkit 后端配合插件）：监听 `hzl:backend-skin` 插件消息，把晚到皮肤 textures 写入 Bukkit PlayerProfile；profile-skin 新增 `ProfileSkinBackendSync` 在 `ProfileSkinUpdateBroadcaster` 发送前向 `currentServer` 发送版本化 payload；补充测试与 README；`buildAllDistributions` 增加 `collectBackendCompanionJar`。2026-12-29 `backend-companion` 改为标准 Bukkit API + 反射实现并兼容老服务端：不再引用 Paper `com.destroystokyo.paper.profile.PlayerProfile`；优先反射 Paper PlayerProfile，回退 CraftPlayer/NMS `com.mojang.authlib.GameProfile` properties；编译依赖 Spigot API、`options.release=8`（class major 52），移除 plugin.yml `api-version`，可加载于 Spigot/Paper 1.8+（1.7 未验证）。2026-12-29 补齐 CTD per-server forwarding mode 的 legacy Forge token：`LoginProfilePacketReplacer` 在目标服务器确定后，按 per-server mode 重新校正 `forgeClient` property（`adjustLegacyForgeClientToken`，仅 LegacyForgeConnectionType + 目标 mode LEGACY 时添加，否则移除）；新增测试。`⚠️` = 文档与实现不一致、潜在 bug 或与 AGENT.MD 有张力。
> 维护：改动登录流程/模块/配置/命令/表结构/构建后同步更新本文件与 `AGENT.DETAIL.md` 对应章节（检查 §1/§4/§5/§7/§8/§9/§11）。参考：强制规范 [AGENT.MD](AGENT.MD)；详细附录 [AGENT.DETAIL.md](AGENT.DETAIL.md)；用户文档 <https://docs.h2l.icu>；仓库 [README.md](README.md)、[README.zh-CN.md](README.zh-CN.md)；本地逐模块考古草稿 `.agentcache/memory/*.md`（gitignored）。

## 0. 速览

- **HyperZoneLogin (HZL)**：基于 **Velocity 4.4.1**（CTD 4.4.1-SNAPSHOT）的 Minecraft 代理层统一认证/登录框架（Java 25 + Kotlin 2.4.0 + Gradle 9.8.0）。未认证/未 attach 玩家被限制在等待区，认证并 attach 正式 User 后才放行到游戏区。
- **三层身份分离**：`HyperZoneCredential`（渠道认证/绑定）→ `User`（HZL 账号）→ `InGameProfile`（游戏内 name/uuid，一账号多条）。游戏内身份默认用 `remap.prefix` 生成 HZL UUID（`remap.useHzlUuidAsDefaultIdentity=true`），不直接取渠道 UUID。
- **等待区两模式**（`core.toml` `vServer.mode`）：`outpre`（默认/推荐；Netty 层接管登录，直连认证服或内置 NanoLimbo（`backend-nanolimbo`，支持 1.7～26.4）；在线玩家可走 struck 阻塞认证）与 `backend`（重定向到 Velocity 已注册的真实等待服）。
- **认证模块**：`auth-offline`（本地账号/邮箱恢复/TOTP/session）、`auth-yggd`（Yggdrasil `hasJoined` 多 Entry 并发验证）、`auth-floodgate`（Bedrock/Floodgate 可信渠道）。
- **功能模块**：`safe`（入口限流/冷却/strict/用户名校验）、`data-merge`（MultiLogin/AuthMe 迁移）、`profile-skin`（皮肤提取/MineSkin 修复/缓存/注入/self replay）、`helper-chatsession`（拦截 `CHAT_SESSION_UPDATE`）、`backend-nanolimbo`（内嵌 NanoLimbo 等待区，支持 1.7～26.4，仅 outpre）、`compat-raknet`（Raknetify2 客户端 pipeline 兼容，仅安装 `raknetify` 时生效，可配置）、`ipjoin-broadcast`（玩家进入游戏区时查询 IP 归属地并向游戏区玩家广播，原独立插件内置）。
- **工具链**：`cli`（easydeploy，打进 monolith）、`paper`（`hzl-codecgen` 导出 registry codec/tags）、`vc-runtest`（本地 Velocity 测试桥接）、`buildSrc`（运行库清单 Gradle 插件）。
- **关键入口**：`HyperZoneLoginBootstrap.java` → `HyperZoneLoginMain.onEnable`；`LoginManager`；`VelocityHyperZonePlayer`；`VelocityNetworkModule`；`OutPreVServerAuth` / `BackendAuthHoldListener`。
- **先读**：`AGENT.MD` → §4（登录全链路）→ §5（身份/数据）→ §7（模块速查）→ §10（开发指南）→ §11（已知坑）；细节查 `AGENT.DETAIL.md`。

## 1. 仓库与模块总览

| 模块 | 路径 | 插件 id / 入口 | 职责 |
|---|---|---|---|
| api | `api/` | 库 `icu.h2l.login:api:1.0.0-SNAPSHOT`（mavenLocal） | 公共契约：事件、模型、Exposed 表、Provider、配置/消息/依赖抽象；无运行态 |
| velocity | `velocity/` | `hyperzonelogin`；`HyperZoneLoginBootstrap`（Java）→ `HyperZoneLoginMain` | 主插件：启动、DB/迁移、登录编排、玩家会话、网络注入、等待区、命令、i18n、内置模块注册 |
| cli | `cli/` | `icu.h2l.login.cli.Main`（打进 monolith；`easydeploy`） | 部署 Velocity+Paper、生成配置/脚本、预取运行库 |
| paper | `paper/` | `hzl-codecgen`；`CodecDumpPlugin` | 导出原版 registry codec/tags（旧版 HzLimbo 协议工具，当前保留） |
| vc-runtest | `vc-runtest/` | `vc-runtest`；`VcRuntestPlugin` | 本地运行 Velocity 做运行时测试 |
| auth-offline | `subplugin/auth-offline/` | `hzl-auth-offline`；`AuthOfflineBootstrap`/`OfflineSubModule` | 离线账号认证 |
| auth-yggd | `subplugin/auth-yggd/` | `hzl-auth-yggd`；`AuthYggdBootstrap`/`YggdrasilSubModule` | Yggdrasil 在线验证 |
| auth-floodgate | `subplugin/auth-floodgate/` | `hzl-auth-floodgate`；`AuthFloodgateBootstrap`/`FloodgateSubModule` | Floodgate/Bedrock 渠道（需 floodgate） |
| safe | `subplugin/safe/` | `hzl-safe`；`SafeBootstrap`/`SafeSubModule` | 入口限流/冷却/strict/用户名校验 |
| data-merge | `subplugin/data-merge/` | `hzl-data-merge`；`DataMergeBootstrap`/`MergeSubModule` | MultiLogin/AuthMe 迁移 |
| profile-skin | `subplugin/profile-skin/` | `hzl-profile-skin`；`ProfileSkinBootstrap`/`ProfileSkinSubModule` | 皮肤提取/修复/缓存/注入/replay |
| helper-chatsession | `subplugin/helper-chatsession/` | `hzl-helper-chatsession`；`HelperChatSessionBootstrap`/`HelperChatSessionSubModule` | 拦截后端 `CHAT_SESSION_UPDATE` |
| backend-nanolimbo | `subplugin/backend-nanolimbo/` | `hzl-backend-nanolimbo`；`NanoLimboPlugin`/`NanoLimboSubModule` | 内嵌 NanoLimbo 等待区（1.7～26.4，仅 outpre；vendored NanoLimbo 1.16.0 源码） |
| compat-raknet | `subplugin/compat-raknet/` | `hzl-compat-raknet`；`CompatRaknetBootstrap`/`CompatRaknetSubModule` | Raknetify2 客户端 pipeline 兼容（需 `raknetify`） |
| ipjoin-broadcast | `subplugin/ipjoin-broadcast/` | `hzl-ipjoin-broadcast`；`IpJoinBroadcastBootstrap`/`IpJoinBroadcastSubModule` | 进服 IP 归属地广播（`GameAreaEnterEvent` 触发；查询 uapis.cn 并广播给游戏区玩家） |
| buildSrc | `buildSrc/` | Gradle 插件 `icu.h2l.runtime-dependencies` | `needPackageCompileOnly` + 生成运行库清单 |

**依赖**：`api` ← `velocity`（`implementation`，主 jar 打入 api classes）；subplugin `compileOnly(:api)` + velocity-api（运行时由主插件提供 api 类）。`velocity` 还 `implementation(:cli)`（源码未 import，主要供 monolith）。`data-merge` 额外 compileOnly 三个 auth 模块。`monolithJar` 合并 11 个内置模块 + cli classes（排除各模块 `velocity-plugin.json` 与运行库清单），由 `EmbeddedModuleRegistry` 反射实例化。`velocity` 兼容层按 `-PvelocityCtd=true` 在 `src/official/kotlin` / `src/ctd/kotlin` 切换。源码约 4.2 万行（velocity 1.68 万/114 文件、api 5.7k/70、auth-offline 5.4k/47、auth-yggd 3.7k/41、profile-skin 2.6k/29、helper-chatsession 2.3k/23、auth-floodgate 2.3k/29、data-merge 1.7k/23、cli 1.9k/13、safe 1.1k/21；另含 vendored NanoLimbo 1.16.0 源码；各模块行数含测试）。

## 2. 构建、测试、运行与发布

- **工具链**：Gradle **9.8.0**（wrapper 腾讯镜像）、JDK **25** toolchain（foojay）、Kotlin **2.4.0**、Velocity/CTD **4.4.1 / 4.4.1-SNAPSHOT**、Configurate 4.2.0（配置模型/HOCON 迁移兼容）、tomlj 2.2.0（TOML 解析/输出）、Adventure 4.19.0、Exposed 0.58.0、HikariCP 5.0.1、Netty **4.2.22.Final**、Floodgate 2.2.5-SNAPSHOT、Paper API `26.4.build.+` + paperweight `2.0.0-beta.24`。
- **版本号**（`build.gradle.kts:34-187`，配置期）：`baseVersion + suffix + "-" + git8`；`WEEKLY`=`YY.Www.patch`（ISO 周），其余=`YY.M.patch`；当前预期 `26.12.2-SNAPSHOT-49d6f79`。git id：`-PversionGitOverride` → 环境变量 `HZL_GIT_ID/GITHUB_SHA/...` → `.git/HEAD`。`gradle.properties`：`versionPatch=2`、`releaseChannel=SNAPSHOT`、`apiVersion=1.0.0`、`apiReleaseChannel=SNAPSHOT`；`printVersionInfo` 打印分量；API 版本独立。
- **Spotless**：只配 `licenseHeader`（AGPL-3.0-or-later，`HEADER.txt`），无 ktlint/ktfmt；只覆盖 `.kt` 与列出的 Gradle KTS，不含 Java 源与 buildSrc；`check` 依赖 `spotlessCheck`。本工作区 `gradlew` 无执行位（用 `bash ./gradlew` 或 `chmod +x`）；Gradle wrapper 需写 `~/.gradle`（沙箱只读会失败）。
- **产物/命令**：
  - `./gradlew build` 全量；`:velocity:jar` → `velocity/build/libs/HyperZoneLogin-<ver>.jar`（split 主插件，含 api classes、`velocity-plugin.json`、运行库清单）；`:velocity:monolithJar` → `...-all.jar`（主插件 + 10 内置模块 + cli；`Main-Class: icu.h2l.login.cli.Main`）；`buildMonolith`/`collectPluginJars` → `build/HZL/`；`collectSplitPluginJars` → `build/HZL-split/`；`buildCtdDistributions` → 独立 `--no-daemon :velocity:jar :velocity:monolithJar -PvelocityCtd=true` → `build/HZL-ctd/`。
  - `:api:publishToMavenLocal` → `icu.h2l.login:api:1.0.0-SNAPSHOT` + sources；`:paper:build` → `paper/build/libs/paper-<ver>.jar`；`:vc-runtest:runVelocity`；`spotlessApply`/`spotlessCheck`；`printVersionInfo`。
- **运行时依赖**：第三方库**不打进 jar**。`buildSrc` 的 `needPackageCompileOnly` = `compileOnly` + `needPackage`；`generateRuntimeDependencyMetadata` 生成 `META-INF/hzl/runtime-dependencies.properties`（`count` + 每组 `group/name/version/sha256(Base64)`，含传递依赖）。启动时 `HyperZoneLoginBootstrap` 构造器先 `loadRuntimeLibraries()`：`HyperDependencyManager` 按阿里云→腾讯→Maven Central 下载校验到 `<dataDir>/libs`，经 `RelocatingDependencyPathProcessor`（bStats 重定位 `icu.h2l.login.libs.bstats`）后反射 `addPath` 注入 classloader；失败抛错。`auth-offline`/`data-merge` 独立插件也各自加载清单（`cli` 用 `META-INF/hzl/cli-runtime-dependencies.properties`）。`velocity` 的 bStats 编译期桩由 `relocateBstatsCompileOnlyJar` 生成到 `velocity/.gradle/hzl/compile-only/`。CTD 必须独立 `--no-daemon` 子进程构建（避免 Kotlin 增量编译器 `FilePageCache` 冲突）。`ProcessResources` 用 `doLast` 替换 `velocity-plugin.json` 的 `${pluginVersion}`。
- **CLI**：`Main`→`DependencyBootstrap`→`CliEntrypoint`→`HzlCli`→`easydeploy`；`java -jar build/HZL/HyperZoneLogin-<ver>-all.jar easydeploy`。常用参数：`--velocity-port`(25577)、`--game-port`(30067)、`--bind`(0.0.0.0)、`--forwarding-secret`、`--plugin-jar`（缺省自动复制当前 monolith jar）、`--overwrite`、`--paper-version`(latest)、`--paper-config auto|modern|legacy`、`--no-paper-download`、`--list-paper-versions`、`--velocity-version`(latest)、`--no-velocity-download`、`--list-velocity-versions`。生成 `velocity/`（toml/secret/启动脚本/插件）、`play/`（server.properties、paper-global.yml 或 paper.yml、spigot.yml、启动脚本）、根 `start-all.bat`/`stop-all.bat`；不生成 `eula.txt`/`start.toml`（需手建 `velocity/plugins/hyperzonelogin/start.toml` 且 `ready=true`）。下载源 PaperMC v3 API；失败只告警、退出码仍 0。默认等待区依赖插件默认 `core.toml`（outpre + 内嵌 `backendNanolimbo` + `authHost:authPort=127.0.0.1:30066`），不部署独立 lobby（详见 `AGENT.DETAIL.md` §2）。
- **paper**：`CodecDumpPlugin`（`hzl-codecgen`）启动即导出 + `/codecgen`（`hzl.codecgen`）→ `plugins/hzl-codecgen/{codec,tags}_<key>.snbt`，并打印 8 个关键 clientbound 包 id。当前内置 HzLimbo 已删除，本工具保留用于 limbo 协议研究/未来扩展；内嵌 NanoLimbo 的协议资源来自 vendored `subplugin/backend-nanolimbo/NanoLimbo/src/main/resources/dimension/`。
- **vc-runtest**：`./gradlew :vc-runtest:runVelocity`；`run/` 生成 `velocity.toml`（25575；play 30067；outpre-auth 30066；online-mode=false）、`forwarding.secret`、bStats 禁用、`plugins/hyperzonelogin/start.toml`（ready=true）。`VcRuntestPlugin` 实现 `HyperZoneApi`，用 child-first 类加载器从 `java.class.path` 侧载 `HyperZoneLoginMain` 与各模块（不复制 split 包、不做运行库下载/bStats）；runtimeClasspath 含 `backend-nanolimbo`，启动时会在 30066 拉起内嵌 NanoLimbo（已实跑验证）。⚠️ README 已过时（`VcRuntestBootstrap`/`collectSplitPluginJars`/`bundleDir` 均不存在）。
- **CI**：`weekly-release.yml` 周日 18:00 UTC + 手动：`clean build buildAllDistributions -PreleaseChannel=WEEKLY`，可选 CTD（`continue-on-error`），发布 `weekly-YYYY.Www` prerelease（tag 4 位年，Gradle 版本 2 位年）；`gemini-review.yml` 用 Gemini 审 PR diff。⚠️ 文档漂移：`cli/README.md`、`velocity/README.md`、`vc-runtest/README.md`、各模块 README 多处过时（详见 `AGENT.DETAIL.md` §13.3）。

## 3. 核心启动与模块加载（`HyperZoneLoginMain.onEnable`）

1. `HyperZoneLoginBootstrap` 构造：`loadRuntimeLibraries()` → `new HyperZoneLoginMain(...)` → `HyperZoneApiProvider.bind(this)`；`onEnable` 调 `runtime.onEnable` 后初始化 bStats（id 30691）；`onDisable` 调 `runtime.onDisable()`（关闭 claim 执行器 + `DatabaseManager.disconnect()`）并关闭 bStats。
2. `registerApiLogger()`；`StartConfigLoader.load(dataDir)` 读 `start.toml`（`language`、`ready`）；`ready != true` 直接 return。
3. 用 `start.toml.language` 绑 `ConfigCommentI18nService`；`loadCoreConfig()` 读 `core.toml` → `CoreConfig`；用 `messages.defaultLocale` 重绑注释翻译；`HZLConfigRegistry.register("core", coreConfigAccess)`。
4. `CredentialChannelRegistryImpl`；`MessageService.load(coreConfig.messages)`（复制内置 `messages/{en_us,zh_cn}.toml`，扫描 `messages/**` 合并）；绑 `HyperZoneMessageServiceProvider`。
5. `connectDatabase()`：SQLITE（Hikari 单连接 + WAL）/MYSQL/MARIADB；H2 直接抛错；未知类型回退 SQLite。`DatabaseManager.connect()`。
6. `LegacySchemaMigrator.migrateStructure()` → `createBaseTables()`（`hzl_user` 再 `in_game_profile`+`binding_code`）→ 构造 helper → `migrateLegacyUserData()` → `dropLegacyUserColumns()` → `BindingCodeDatabaseHelper`。
7. 构造 `VelocityHyperZoneUserService`（绑 `HyperZoneUserServiceProvider`）→ `InGameProfileSyncService` → `LoginManager`（绑 `HyperZoneCredentialFlowProvider`）→ `BackendRuntimeProfileCompensator` → `UserBindingCodeService`（绑 `CredentialChannelRegistryProvider`）。
8. 选等待区适配器：`normalizeVServerMode`：空/`auto`/`limbo` → 警告回退 `backend`；`outpre` 且地址有效 → `OutPreVServerAuth.init()`（注册虚拟 server `authLabel`，默认 `outpre-auth`）；`backend` 且 `fallbackAuthServer` 非空 → `BackendAuthHoldListener`；否则报错。
9. `HyperChatCommandManagerImpl.bindVServer(proxy, adapter)`；注册 adapter 事件与 `UnAttachedPlayerListener`；注册 `exit`、`rename`、`bindcode`(别名 `bcode`)、`unbind`(别名 `unlink`)；`debug.slowTest.enabled` 时注册 `over`。
10. `VelocityNetworkModule.install(plugin)`（核心硬依赖，不走子模块）。
11. `registerConfiguredEmbeddedModules()`：`backendNanolimbo`（仅 outpre）、`authFloodgate`、`authOffline`、`authYggd`、`safe`、`profileSkin`、`dataMerge`、`helperChatSession`、`compatRaknet`。规则：`core.toml` 的 `modules.*` 开关 false → 跳过；同名外部插件已加载 → 跳过内置；`requiredPluginIds` 缺失（floodgate）→ 跳过；反射类不存在（split 包）→ 跳过；`registerModule` 捕获异常只记日志。随后 `fireTableSchemaCreateAll()` 触发 `TableSchemaEvent(CREATE_ALL)`（幂等，模块仍自行建表）。
12. 注册 `/hzl` Brigadier 命令；`needsBackendInitialProfileCompat()`（backend）时注册 `BackendProfileLayerCompatListener`、`BackendLoginProfileReplaceListener`。
13. 注册监听器：`AttachedUserInitialGameProfileListener`、`LoginProfileReplaceDefaultListener`、`backendRuntimeProfileCompensator`、`LoginVerifyListener`、`PlayerAreaLifecycleListener`、`HyperZonePlayerManager`；SNAPSHOT 打印内测警告。

**模块加载**：内置 spec 在 `velocity/.../module/EmbeddedModuleRegistry.kt`（`configKey/displayName/externalPluginId/implementationClassName/requiredPluginIds`），反射无参构造 `HyperSubModule`。外部插件在 `onEnable` 检查 `hyperzonelogin` 后 `HyperZoneApiProvider.get().registerModule(XxxSubModule())`（→ `HyperZoneLoginMain.registerModule`）。⚠️ 外部插件“will wait until available”只打印 warning、无重试；`backend-nanolimbo` split 入口由核心模块开关/`vServer.mode` 决定是否加载，`compat-raknet` split 入口检查 `modules.compat-raknet`；其余 split 插件仍不检查核心开关。
**重载**：`/hzl reload` → 重读 `core.toml`（含注释 i18n/`HZLConfigRegistry`）→ `HZLConfigRegistry.reloadAll()` 刷新全部已注册模块配置（`safe`/`auth-offline`/`auth-yggd`/`auth-floodgate`/`helper-chatsession`/`compat-raknet`，模块覆写 `HZLConfig.reload()` 同步运行时快照）→ 重载消息 → 同步 slow-test 命令；`backend-nanolimbo` 的 `settings.yml` 不在此路径，使用 `/hzl-limbo restart` 重载；**不**重载 DB 连接、adapter 选择、命令/监听器；`profile-skin` 配置仍为启动快照，`data-merge` 每次迁移重读文件。

## 4. 登录全链路

### 4.1 阶段 0：Netty 登录拦截与 PreLogin

`VelocityNetworkModule.install` 反射包裹 `ConnectionManager.serverChannelInitializer`（客户端）与 `backendChannelInitializer`（后端），并在 `ListenerBoundEvent` 补注入既有端口。

- 客户端 pipeline：`NettyLoginSessionHandler`（挂在 Velocity `"handler"` 前）接管 `ServerLoginPacket`/`EncryptionResponsePacket`；默认在连接初始化时插入，启用 `compat-raknet` 后延迟到 `channelActive` 插入，确保 Raknetify2 监听器先于 HZL 收到加密响应：
  1. 校验 `IdentifiedKey`（1.19–1.19.2 强制；无效/缺失分支 `disconnect` 后立即 `return`）→ fire 原生 `PreLoginEvent`（`forceOfflineMode` 等）。
  2. 反射 `inbound.fireLogin` 后 fire `OpenPreLoginEvent(uuid, userName, host, playerIp, channel)`（`@AwaitingEvent`）：可改 `isOnline`（默认 true）、`allow`、`disconnectMessage`；`resolvedOnlineMode = event.isOnline && !preLogin.isForceOfflineMode`。
  3. 加密握手（1.20.5+ 离线也发加密包；低版本仅在线模式发）；解密后 `doLogin`。
  4. `doLogin`：`actualUuid = holderUuid ?: RemapUtils.genUUID(username, remap.prefix)`；fire `OpenStartAuthEvent(userName, userUUID, serverId, playerIp, channel, isOnline)`，预置 `gameProfile = GameProfile(actualUuid, username, [])`；可改 `gameProfile/allow/disconnectMessage`。
  5. `createHandler`：`serverAdapter is OutPreVServerAuth` → `OutPreAuthSessionHandler`；否则 Velocity 原生 `AuthSessionHandler`（backend）。`mcConnection.setActiveSessionHandler(LOGIN, handler)` 并移除自身。
- `HyperZonePlayerManager` 监听 `OpenPreLoginEvent`（priority `Short.MIN_VALUE`，最后执行）创建 `VelocityHyperZonePlayer`：`loginIdentity = ClientLoginIdentity(loginName, loginUuid ?: genUUID(name, prefix))`，`isOnlinePlayer = resolvedOnlineMode`；按 channel 映射；`DisconnectEvent` 触发 `PlayerAreaLifecycleListener.onDisconnect` 并清凭证/缓存。
- 客户端 pipeline 末尾挂 `ServerLoginSuccessPacketReplacer`；后端 pipeline 挂 `LoginProfilePacketReplacer`（`sl_r_rpl`），backend 另有 `BackendWaitingAreaPlayerInfoFilter`（可配）。

### 4.2 阶段 1：初始 GameProfile 校验

`GameProfileRequestEvent` → `LoginVerifyListener` fire `VerifyInitialGameProfileEvent(connection, gameProfile)` 并 `join`：`AttachedUserInitialGameProfileListener`（已 attach 且与活动 IGP 语义一致→`pass=true`）；`BackendProfileLayerCompatListener`（backend 临时档案 `HZL`+`check` UUID→pass）；`FloodgateGameProfileListener`（识别 Floodgate→`acceptInitialProfile`→pass）。仍 `pass=false` → 以 `MessageKeys.Player.PLUGIN_CONFLICT`（i18n）断开。

### 4.3 阶段 2：进入等待区 / 认证触发

**A. outpre（`OutPreVServerAuth` + `OutPreAuthSessionHandler`）**

`activated()` → `prepareLoginConnection` → `outPre.beginInitialJoin(player, handler)`：`injectProxyPlayer(player)`（仅一次）、创建 `OutPreInitialJoinSession`、登记 `states[channel]`/`initialJoinSessions[channel]`、`suspendMessageDelivery()`、`session.onLoginActivated(this)`。模式：`shouldUseBlockingMode = vServer.outpre.struckOnlineMode && hyperPlayer.isOnlinePlayer`。

- **阻塞认证（struck，在线玩家）** `BlockingInitialJoinSession`：客户端停在 LOGIN 阶段，先 `publishAuthStartEvent` → `LoginManager.dispatch`；成功且 attach → `OutPreVServerAuth.onVerified` → `session.onVerified` → `handler.finalizeVerifiedLogin`（未发 success 时先把 `loginSuccessIdentity` 设为活动 IGP；fire `GameProfileRequestEvent` → `ProfilePropertiesApplySupport.applyAsync` → 写 profile → `PermissionsSetupEvent` → `LoginEvent` → 注册连接）→ `sendLoginSuccess()`（经 `ServerLoginSuccessPacketReplacer` 记录最终身份）→ 客户端 `LoginAcknowledged` → `enterPostLoginPhase`（CONFIG/PLAY、`PostLoginEvent`）→ `onClientLoginCompleted` → `finishRegisteredLogin` → `runWhenFloodgateSkinReady`（Floodgate 且代理 UUID 与登录身份一致时最多等 2s 让 `textures` 到达）→ `release` → 连目标服（`resolveReleaseTarget`：记住的 returnTarget 或 Velocity 初始目标）。失败/超时/无 claim → `fallbackToWaitingArea`：改为 `BridgeWaitingAreaJoinSession`（复用 `OutPreState`，`shouldPublishAuthStartAfterJoin=true`），补发 success（未 attach → `loginSuccessIdentity` 回退 `loginIdentity`），进入等待区并在桥接上认证服后再次 dispatch（`source=onAuthServerJoined`；`auth-yggd`/`auth-floodgate` 对本次会话已派发过的 channel 跳过重复验证，避免重复提示和“先通过、后失败”的矛盾结果；`/rename`、`/hzl re` 的显式重派发不受影响；仍失败则需手动 `/login` `/register`）。
- **等待区桥接（离线玩家或关闭 struck）** `BridgeWaitingAreaJoinSession`：`onLoginActivated` 先解析登录成功身份（已 attach → 活动 IGP；否则 fire `ResolveLoginSuccessIdentityEvent`，离线已绑定账号由 auth-offline 预解析为活动 IGP；未解析回退 `loginIdentity`）再 `sendLoginSuccess()`（身份=`loginSuccessIdentity`）→ `LoginAcknowledged`/PostLogin → `onClientLoginCompleted` 建 `OutPreBackendBridge`（自建 `VelocityServerConnection` + 真实 Netty 连到 `authHost:authPort`，可伪造 `presentedHost/Port/PlayerIp`；`presentedPlayerIp` 经 `resolveForwardedPlayerIp` 用于转发 IP）→ 切换 `OutPreClientBridgeSessionHandler` → 连上认证服 `onJoined` → `onAuthServerJoined`：`hasConnectedToAuthServerOnce=true`、`resumeMessageDelivery()`、`publishAuthStartEvent(source=onAuthServerJoined)`（dispatch 认证）、fire `VServerJoinEvent`（区域事件/离线提示）。认证成功 attach → `onVerified` → `finishVerifiedFlow`：若已发 success 且 `loginSuccessIdentity` 与 attach 后活动 IGP 不一致（如等待区 `/bindcode use` 绑定到不同 UUID 档案），`reconnectForIdentityMismatch` 提示并断开重连（15s 内防循环；在线需 struck、离线依赖下次预解析）→ 否则 `finalizeVerifiedLogin`（已发 success 故不改 `loginSuccessIdentity`）→ `finishRegisteredLogin` → `runWhenFloodgateSkinReady`（同上，等待 Bedrock 皮肤后再放行）→ `releaseToVelocity` → 连目标服。
- `OutPreState`：`inAuthHold`、`hasConnectedToAuthServerOnce`、`verifiedExitPending`、`initialFlowPending`、`returnTargetServerName`、`authTargetLabel`；`needsAuthServerProtection = inAuthHold || !hasConnectedToAuthServerOnce || initialFlowPending`，期间 `ServerPreConnectEvent` 拦截切服（记住目标，若 `rememberRequestedServerDuringAuth=true`）。`/exit`：`exitWaitingArea`（`initialFlowPending` 时直接断开；否则标记 `EXIT_REQUEST` 回目标服）。`/hzl re` → `reJoin`：已 attach 返回 `REAUTH_ALREADY_VERIFIED`；仅当仍在等待区（`isPlayerInWaitingArea`）时重新 dispatch，不重建 state/不桥接；不在等待区返回 `AUTH_FLOW_UNAVAILABLE`。

**B. backend（`BackendAuthHoldListener`）**

- `PlayerChooseInitialServerEvent`：`injectProxyPlayer(player)`，已 attach 放行；否则记录 `BackendHoldState`（记住 initialServer 为 returnTarget）、`startAuthHold`（直接 `LoginManager.dispatch`，metadata `source=backend-auth-hold`）、`suspendMessageDelivery()`、`event.setInitialServer(fallbackAuthServer)`。
- `ServerPreConnectEvent`：hold 保护期内只允许去 `fallbackAuthServer`；其他目标记住并提示 `MUST_VERIFY_BEFORE_TRANSFER`（首次重定向等待服，之后 deny）。`ServerPostConnectEvent`：当前服==authServer → `onAuthServerJoined`（`hasConnectedToAuthServerOnce=true`、fire `VServerJoinEvent`；若 `verifiedExitPending` 则放行）。`onVerified`：`inAuthHold=false`；未连过等待服 → `verifiedExitPending=true`；否则 `connectVerifiedPlayerToTarget`（记住目标服或 Velocity 初始目标）。
- compat（仅 backend）：`BackendProfileLayerCompatListener`（OpenStartAuth 换临时档案 + VerifyInitial 放行 `HZL`/`check` 档案）、`BackendLoginProfileReplaceListener`（`PostOrder.LATE` 对等待服强制临时档案）、`BackendRuntimeProfileCompensator`（监听 `UserAttachedEvent`，按 `name-hot-change`/`uuid-hot-change` 热改在线 `ConnectedPlayer` 并重写 Velocity 索引；`isRegisteredInProxy` 已修正为 UUID/名称任一命中）、`BackendWaitingAreaPlayerInfoFilter`（Netty 过滤等待区 `UpsertPlayerInfoPacket`，受 `player-info-compensation` 控制）。

**放行闸门**：`UnAttachedPlayerListener`（`ServerPreConnectEvent`，priority `Short.MIN_VALUE`）——未 attach 玩家只能去等待区（或 adapter 内部持有），否则 deny/重定向；找不到 `HyperZonePlayer` 或异常 → deny+踢出（`MISCONFIGURED_DISCONNECT`）。

### 4.4 阶段 3：认证模块 claim 与并发 dispatch（`LoginManager`）

- 触发：outpre 的 `publishAuthStartEvent`（beginInitialJoin/onAuthServerJoined/reJoin）与 backend 的 `startAuthHold` 直接调 `LoginManager.dispatch(proxyPlayer, hyperZonePlayer, metadata)`；`dispatch` 开头 fire `VServerAuthStartEvent`（监听器异常只记日志，不阻断认证）。
- `dispatch`：已 attach → `ALREADY_VERIFIED`；fire `LoginHandleRequestEvent`（各模块 `event.claim(moduleId) { ctx -> CompletableFuture<LoginHandleResult> }`）；无 claim → `NO_CLAIMS`；`runClaims` 并行执行全部 claim，**默认 12s 超时**（`DEFAULT_TIMEOUT_MILLIS=12_000`），首个成功短路并 cancel 其余。
- claim 结果：`success=true` 且已 attach → `SUCCESS`；`success=true` 带 `credential` → `submitCredentialByChannel`（同 channel 已有凭证抛错，需先 `replaceCredential`）→ `bindSubmittedCredential` → `overVerify`：已 attach → `onUserAttached`；否则 `resolveAuthenticatedUser(player)`（取已提交凭证 `getBoundUserUUID()` distinct：空→null；多个冲突→抛错；1 个→查 User，不存在抛错）→ `attachUser(player, user.id)`（先 `attachInGameProfileIfNeeded` 再 `userService.attachUser` 写缓存 + fire `UserAttachedEvent`）。`InGameProfileConflictException` → 发 `INGAME_PROFILE_CONFLICT` 并重抛（**保留凭证**）；其他异常 → 清 `credentialsByChannel` 并记失败；正常返回但未 attach（认证成功、凭证未绑定任何 User，已发 `VERIFIED_UNBOUND`）→ **保留已提交凭证**并记失败（等待区重新派发时 `submitClaimedCredential` 会用同渠道最新凭证替换，保证 `/rename`、`/bindcode use` 可用；跨渠道仍拒绝覆盖）。`success=false` 记失败，全部失败 → `ALL_FAILED`。
- 结果：`SUCCESS/ALREADY_VERIFIED/NO_CLAIMS/ALL_FAILED/TIMEOUT/INTERNAL_ERROR`。`LoginHandleResult.userUUIDHint` 在 `overVerifyInternal` 消费：凭证未解析出 User 时校验 `canResolveUser` 后按 hint 解析；与凭证解析结果不一致则抛错。`overVerify` 在 `debug.slow-test.enabled` 时被屏蔽（发 `BLOCKED_BY_SLOW_TEST`），仅 `/over` 走 `overVerifyBySlowTestCommand` 绕过。
- `LoginManager` 还维护 `credentialsByChannel`、`readyTransitionOwners`、`notifiedReadyPlayers`、`lastReadyConflictPlayerIds`；断线时 `onPlayerDisconnected` 清理凭证与后两者，`onUserAttached` 异常路径会移除 `notifiedReadyPlayers` 以便重试。

### 4.5 阶段 4：attach 与 InGameProfile 编排

- `attachInGameProfileIfNeeded(player, userUUID)`：取当前 channel 凭证；`name = credential.getRegistrationName()?.trim()`（空则跳过）；`uuid = credential.getSuggestedGameUuid() ?: userService.defaultGameUuid(name)`；`findInGameProfileByUuid(uuid)`：已存在直接复用（属于其他 User 仅告警跳过），不存在才 `createInGameProfile(userUUID, InGameProfileCandidate(channel=credential.channelId, name, uuid))`。
- `userService.attachUser(player, userUUID)`：查 User → `getActiveInGameProfile(user.id)` → `bindAttachedUser(user, activeIdentity)` → fire `UserAttachedEvent`（不 join）→ 返回 User。`attachUser` 只 attach User + 事件，不写 IGP（读取 IGP 仅用于缓存）。
- `onUserAttached` → `tryLeaveWaiting`：要求 `hasAttachedUser()` 且 `getProxyPlayerOrNull()!=null`；`readyTransitionOwners` 保证同 User 仅一个会话迁移；扫描在线同 User 其他会话（仍在等待区且未通知过则忽略，否则 `PROFILE_CONFLICT_SELF/OTHER` 并中止）；`notifiedReadyPlayers.add` 去重；`markWaitingAreaLeavePending(VERIFIED)`；`serverAdapter.onVerified(player)`。
- `createUser(credential)`：要求凭证提供 `getRegistrationName()`；`remap.useHzlUuidAsDefaultIdentity=true`（默认）→ 初始 IGP UUID 恒为 `defaultGameUuid(name)`；false → `getSuggestedGameUuid() ?: defaultGameUuid(name)`。`createTrustedUser` 最多重试 3 次；失败回滚先删已写入的 IGP 再删 User（避免孤儿 IGP）。`defaultGameUuid(name) = UUID.nameUUIDFromBytes("${remap.prefix}:$name")`（**大小写敏感**，默认前缀 `HyperZone`）。
- `validateInGameProfileCandidate(userUUID?, candidate)`：空名→拒绝；UUID 已被任何 User 占用→拒绝（全局唯一）；`name_lower` 属于其他 User→拒绝（同 User 可同名不同 UUID）。`createInGameProfile` 冲突抛 `InGameProfileConflictException`，若 User 无 active 则设为新记录。`switchActiveInGameProfile` 只切指针（`/hzl user use` 负责更新玩家缓存）。

### 4.6 阶段 5：登录成功包、档案替换与属性注入

- **`ServerLoginSuccessPacketReplacer`**（客户端 channel outbound）：拦截 `ServerLoginSuccessPacket` → fire `ServerLoginSuccessEvent`（可改 `uuid/username/properties` 并置 `rewritePacket=true`）→ **无条件** `markLoginSuccessIdentity(ClientLoginIdentity(msg.username, msg.uuid))`（事件改写后的最终值）→ `markLoginSuccessSent()` → 自移除 → 写出。outpre 的 `mcConnection.write(success)` 与 backend 的 Velocity 原生写包都经过该 pipeline handler，因此两条路径都触发事件并记录身份（阻塞流程=IGP；桥接/回落流程=loginIdentity）。
- **`LoginProfilePacketReplacer`**（后端 channel outbound，`sl_r_rpl`）：首次写 `ServerLoginPacket` 时初始化：取 `ServerConnection` 目标 server；limbo 登录服（`LimboVServer.isLimboLoginServer`）直接 retire；`initialProfile`：未 attach → `getTemporaryGameProfile()`（会话创建时生成的 `HZL<6位随机>` + `check` UUID），已 attach → `getApplyGameProfile()`（触发 `ProfilePropertiesApplyEvent`）；fire `LoginProfileReplaceEvent`（`join`）：
  - `LoginProfileReplaceDefaultListener`（NORMAL）：与当前 Velocity `GameProfile` 语义比较，不同则 `profile=initialProfile; modified=true`；`BackendLoginProfileReplaceListener`（LATE，backend 且目标==fallbackAuthServer）强制临时档案；`FloodgateLoginProfileReplaceListener`（LAST，`authChannelId=="floodgate"`）等待区→临时档案、已 attach→`getApplyGameProfile()`。
  - `modified=true`：重写 `ServerLoginPacket`（`(name, uuid)` 构造，兼容 holderUuid）与 modern forwarding 的 `LoginPluginResponsePacket`（`PlayerDataForwarding.createForwardingData`，从原 content 跳过 32 字节签名读 VarInt 版本）；收到 `LoginPluginResponsePacket` 后 retire；`modified=false` 立即 retire。异常时记录错误、fire `exceptionCaught`、退役并转发原包（`ServerLoginSuccessPacketReplacer` 同样保证不吞包、promise 正常完成）。
- **`ProfilePropertiesApplySupport`**：`apply/applyAsync` 触发 `ProfilePropertiesApplyEvent(hyperPlayer, baseProfile, properties)`；监听器可增删改 `properties`；核心组装 `GameProfile(base.id, base.name, event.properties)`；异常时记错误并返回 baseProfile（降级）。`resolveBaseProfile` 会合并代理玩家当前档案已有属性（如 Floodgate 写入的 `textures`）与基础档案属性，避免重建档案丢失外部渠道皮肤。
- **区域事件**：`PlayerAreaLifecycleListener`（按 channel 维护 `WAITING/GAME`）：`VServerJoinEvent` → 记录 WAITING（若之前 GAME 先 `GameAreaLeaveEvent(AUTH_REQUIRED)`）→ `WaitingAreaEnterEvent(AUTH_REQUIRED)` + `player.enter-waiting-area`。`ServerPostConnectEvent`：`logicalWaiting = !hasAttachedUser() || adapter.isPlayerInWaitingArea(player)`；逻辑等待直接返回；从 WAITING 转出 → `WaitingAreaLeaveEvent(pendingReason ?: VERIFIED)` + `GameAreaEnterEvent(VERIFIED)`；直接进游戏区 → `GameAreaEnterEvent(DIRECT_JOIN)`；同时 `resumeMessageDelivery()`。`onDisconnect`：按当前区域发 Leave 事件。这些事件**仅提示性**，API 注释明确不得用于权限/放行/状态机（⚠️ 代码中 `logicalWaiting` 死分支存在）。

### 4.7 阶段 6：重认证 / 登出 / 解绑

- `/hzl re`：`triggerVServerReJoinForPlayer` → 已 attach 直接提示已认证；否则 `adapter.reJoin`（outpre 等待区内重新 dispatch；backend 重新 hold 并去等待服）。
- `/logout`（auth-offline）：清会话（`OfflineAuthService`）→ `player.resetVerify()` → `LoginManager.resetVerify` 清凭证 + 就绪临时状态，并断线（重新进入需重新认证）；`resetVerify` 本身不清 `cachedUser`/`cachedActiveInGameProfile`。
- `/unbind`（`/unlink`）：`UserUnbindService.unbind` 先确认 `getProxyPlayerOrNull()` 在线（避免删了绑定却无法断开的半完成），再只做 `credential.unbind(user.id)` + 成功后清理重连身份提示并 `proxyPlayer.disconnect`；离线渠道使用 `unbind.disconnected-offline` 文案（提示密码/邮箱/TOTP 随渠道账号移除，需 `/register` 或 `/bindcode use`）；`UnsupportedOperationException` → `unbind.unsupported`；禁止任何建档/重绑/改 IGP 补偿。
- 断线：`HyperZonePlayerManager.onDisconnect` → 区域 leave 事件 → 清 `LoginManager` 凭证、`userService.clear`（清 user/IGP/credential 缓存）、移除 channel 映射。

### 4.8 outpre vs backend 对照

| 维度 | outpre（默认） | backend |
|---|---|---|
| 等待区 | 自建直连桥接 `authHost:authPort`（默认内嵌 NanoLimbo）；不依赖 Velocity 正常注册 | 重定向到 Velocity 已注册的 `fallbackAuthServer` |
| 初始接入 | `NettyLoginSessionHandler` → `OutPreAuthSessionHandler` → `beginInitialJoin` | 原生 `AuthSessionHandler` + `PlayerChooseInitialServerEvent` |
| 认证启动 | blocking：`onLoginActivated` 立即 dispatch；bridge：`onAuthServerJoined` dispatch（fallback 不重复） | `startAuthHold`（选服/`reJoin`）dispatch |
| 放行 | `onVerified` → finalize → release → 连目标服 | `onVerified` → 连目标服（未到等待服则 `verifiedExitPending`） |
| 登录服档案 | limbo 时 replacer retire | `BackendLoginProfileReplaceListener` 强制临时档案 |
| attach 后补偿 | 不需要（finalize 前完成） | `BackendRuntimeProfileCompensator`（可配） |
| 内嵌 NanoLimbo | 仅 outpre 启用 | 禁用 |

### 4.9 核心事件总表

| 事件（`api/event/**`） | 触发位置 | 语义 / 可变字段 | 主要监听者 |
|---|---|---|---|
| `OpenPreLoginEvent` | `NettyLoginSessionHandler`（PreLoginEvent 后） | `@AwaitingEvent`；`uuid/userName/host/playerIp/channel`；`isOnline`、`allow`、`disconnectMessage` | safe（MAX）、auth-offline、`HyperZonePlayerManager`（MIN，创建玩家） |
| `OpenStartAuthEvent` | `NettyLoginSessionHandler.doLogin` | `@AwaitingEvent`；`gameProfile`、`allow`、`disconnectMessage` | floodgate（MAX）、auth-yggd、backend compat |
| `VerifyInitialGameProfileEvent` | `LoginVerifyListener`（`GameProfileRequestEvent`） | `@AwaitingEvent`；`pass` | `AttachedUserInitialGameProfileListener`、floodgate、backend compat |
| `LoginHandleRequestEvent` | `LoginManager.dispatch` | `claim(moduleId, handler) → CompletableFuture<LoginHandleResult>`；并行/12s/首个成功短路 | floodgate（`auth-floodgate:primary`）、offline（`auth-offline:auto-session`）、yggd（`auth-yggd:waiting-area`） |
| `AuthenticationFailureEvent` | auth-offline / auth-yggd 失败时 | 纯通知；`authType`(OFFLINE/YGGDRASIL)、`reason` 枚举、`providerId` 等 | safe（`AuthFailureGuardListener` IP 冷却） |
| `ProfileAuthenticatedEvent` | auth-yggd 成功后/Floodgate 皮肤到达时（`@AwaitingEvent`，join） | `authenticatedProfile/entryId/serverUrl`；Floodgate 用 `entryId=floodgate` | profile-skin（转 fire `ProfileSkinPreprocessEvent`） |
| `ResolveLoginSuccessIdentityEvent` | outpre 等待区桥接 `onLoginActivated`（`sendLoginSuccess` 前；`@AwaitingEvent`，join） | `loginIdentity` 只读；`resolve(identity)` 设置正式身份 | auth-offline（已绑定离线账号 → 活动 IGP） |
| `ProfilePropertiesApplyEvent` | `ProfilePropertiesApplySupport.apply/applyAsync` | `@AwaitingEvent`；`properties` 可改 | profile-skin（注入 textures） |
| `LoginProfileReplaceEvent` | `LoginProfilePacketReplacer.initFields` | `@AwaitingEvent`；`profile`、`modified` | 默认监听（NORMAL）、backend（LATE）、floodgate（LAST） |
| `ServerLoginSuccessEvent` | `ServerLoginSuccessPacketReplacer.write` | `@AwaitingEvent`；`rewritePacket`、`uuid`、`username`、`properties` | 当前无生产监听者（仅测试）；事件后记录 `loginSuccessIdentity`/`markLoginSuccessSent` |
| `UserAttachedEvent` | `VelocityHyperZoneUserService.attachUser` | `@AwaitingEvent`；`profile: User` | profile-skin、backend compensator |
| `InGameProfileLookupEvent` | `InGameProfileSyncService.addMissingInGameProfiles`（`/hzl sync`） | `@AwaitingEvent`；`contribute(candidate)` | floodgate/offline/yggd 反查监听器 |
| `VServerJoinEvent` | outpre `publishWaitingAreaJoinEvent` / backend `fireJoin` | 进入等待区/认证服 | `PlayerAreaLifecycleListener`、`OfflineWaitingAreaEventListener` |
| `VServerAuthStartEvent` | `LoginManager.dispatch`（claims 前） | 通知认证流程开始；监听器异常仅记日志 | 无生产监听者 |
| `WaitingAreaEnter/LeaveEvent`、`GameAreaEnter/LeaveEvent` | `PlayerAreaLifecycleListener` | 仅提示性（`reason`: AUTH_REQUIRED/VERIFIED/EXIT_REQUEST/DISCONNECT/DIRECT_JOIN） | 无生产监听者 |
| `TableSchemaEvent` | `HyperZoneLoginMain.fireTableSchemaCreateAll()`（`CREATE_ALL`，模块注册后）；`DatabaseManager.dropTables()`（`DROP_ALL`，无调用者） | 模块建/删表 | 各模块表管理器（CREATE_ALL 幂等检查） |
| `LoginRenameEvent` | `RenameCommand`（校验通过并替换待建档凭证后） | `@AwaitingEvent`；`oldName/newName`；监听器失败回滚 rename | 无生产监听者（供模块/扩展） |
| 模块私有事件 | `ProfileSkinPreprocessEvent`、`EntryRegisterEvent` 等 | 模块内部 | 模块内监听 |

## 5. 身份与数据模型（强约束）

### 5.1 三层对象与字段边界

| 对象 | 字段/能力 | 禁止 |
|---|---|---|
| `HyperZoneCredential` | `channelId`、`credentialId`、`getBoundUserUUID()`、`getSuggestedGameUuid()`、`getRegistrationName()`、`withRegistrationName(new): HyperZoneCredential`（默认抛 `UnsupportedOperationException`；不支持 rename 的渠道必须显式抛错）、`validateBind`、`bind`、`unbind`（默认抛 `UnsupportedOperationException`）、`onConsumed`、`IPropertiesHolder` | 携带/选择/写入 `InGameProfileCandidate`；attach/bind 中扫描凭证推导游戏身份；rename 时篡改正式绑定 |
| `User` | 仅 `id`(userUUID) + `activeInGameProfileId` | 投影 name/uuid；在 service 长期缓存 |
| `InGameProfile` | 仅 `id`/`userUUID`/`name`/`uuid`（模型无 nameLower，表有） | 存 channel/entry/account；通用 update name/uuid；登录自动改名 |
| `InGameProfileCandidate` | `channel/name/uuid?/channelEntry?/channelAccountId?`（后三者仅诊断） | 落库到 IGP 表 |
| `ClientLoginIdentity` | `(name, uuid)`，连接开始捕获，只读 | 被渠道认证名/UUID 覆盖；当正式身份 |
| `loginSuccessIdentity` | 实际写出的 `ServerLoginSuccessPacket` 身份；未设置回退 `loginIdentity`；仅核心 `markLoginSuccessIdentity` 可写 | 事后改成 IGP；self replay/tab 实时读 IGP |

`HyperZonePlayer` 核心成员：`userUUID`、`loginIdentity`、`loginSuccessIdentity`、`registrationName`（`cachedRegistrationName ?: 提交凭证.getRegistrationName()`，由 `/rename` 显式修改）、`submittedCredential`、`attachedUser`、`activeInGameProfile`、`authChannelId`、`isOnlinePlayer`、`hasAttachedUser()`、`hasLoginSuccessBeenSent()`、`getProxyPlayerOrNull()`、`getTemporaryGameProfile()`、`getAttachedGameProfile()`、`getApplyGameProfile()`、`sendMessage()`、`getSubmittedCredentials()`、`canBind()`、`resetVerify()`；`applyRegistrationName`/`clearRegistrationName` 仅核心与 `/rename` 使用。

### 5.2 表结构（前缀 `database.tablePrefix`，默认 `hz_`）

- `hzl_user`：`id` UUID PK、`active_in_game_profile_id` UUID nullable（无外键）。
- `in_game_profile`：`id` PK、`user_uuid` FK→hzl_user.id、`name` varchar(32)、`name_lower` varchar(32)、`uuid` UUID（`<table>_uuid_unique` 全局唯一）；索引 `user_uuid`、`name_lower`（名称唯一性仅业务层校验）。
- `binding_code`：`code` varchar(32) PK、`user_uuid` FK uniqueIndex、`created_at` long。
- 模块表：`offline_auth`（17 列，name/user_uuid/email 唯一）、`entry_<entryId小写>`（id/name/uuid/pid，unique(name,uuid)）、`floodgate_auth`（id/name/xuid 唯一/user_uuid 唯一/game_uuid 可空）、`skin_cache`/`skin_profile`（user_uuid PK、skin_id FK；表定义已迁至 `profile-skin/api/db`）。均以 `tablePrefix` 前缀化；`TableSchemaEvent.CREATE_ALL` 在模块注册后触发，模块仍会在 `register()` 自行建表。`data-merge` 独立部署时使用 `merge/api/db/MergeTargetTables.kt` 镜像 `offline_auth`/`floodgate_auth`/`entry_*` 结构（改表需同步）。
- 迁移 `LegacySchemaMigrator`：`profile`→`hzl_user`；`profile_id`→`user_uuid`（`in_game_profile`/`binding_code`/`skin_profile`/`offline_auth`/`floodgate_auth`）；删旧 `in_game_profile` 渠道/时间列；旧 `hzl_user.name/uuid` 迁为 IGP 后删列。旧表定义只能在 `database/migration`。
- DB 分层（AGENT.MD §12）：核心表在 `api/.../db/table`；velocity `database/helper` 只单表 CRUD（`UserDatabaseHelper`、`InGameProfileDatabaseHelper`、`BindingCodeDatabaseHelper`/`BindingCodeStore`）；跨表编排只在 `VelocityHyperZoneUserService`。`DatabaseManager` 持 Hikari + Exposed，`executeTransaction` 唯一事务入口；SQLite 单连接 WAL。`onDisable` 会调 `disconnect()`；`dropTables()` 仍无生产调用；`runClaims` 已移到 `claimExecutor`（默认单线程 daemon）执行，但 claim 内仍是同步 DB I/O。

### 5.3 业务规则

- `getUserByName`/`getUserByGameUuid`：查 IGP 表 distinct userUUID，>1 只 warn 取第一条。`getActiveInGameProfile`：指针无效/缺失时取该 User 第一条 IGP 并**写回修正指针**（读带写副作用 ⚠️）。
- 绑定码（`UserBindingCodeService`）：`generate/gen/create`（需已 attach；每 User 一个码，已有复用；10 位 `23456789ABCDEFGHJKLMNPQRSTUVWXYZ`，10 次重试）；`use <code>`：未 attach → 要求会话已有已提交凭证（认证成功但未绑定 User 的 `VERIFIED_UNBOUND` 场景会保留凭证，`/register` 待绑定也会保留）→ `bindSubmittedCredentials`（校验已绑冲突/`validateBind`/`bind`/`onConsumed`）→ `consume(code)` → `attachUser`；无凭证 → `bindcode.use.no-credentials`（提示先完成认证）；已 attach → `mergeUsers(current -> target)`（固定方向：模块 `UserMergeHandler.migrateUserBindings` → IGP `reassignUser` → target 无 active 则沿用 source active → 绑定码迁移/清理 → 删 source User）→ attach target → consume。过期由 `core.bindingCode.expireMinutes`（`BindingCodeConfig`，<=0 永不过期）+ `BindingCodeStore.findCreatedAt` 判定；消息全部走 i18n key（含 player locale）。
- `/unbind`：见 §4.7；`/reUUID` 已移除，UUID 冲突引导 `/bindcode use`。
- `/rename`：按 AGENT.MD §3 实现——仅等待区、未 attach、存在待建档上下文、通过 `getCreateBlockedReason` 校验；更新会话 `registrationName` + `replaceCredential`（`withRegistrationName`）+ fire `LoginRenameEvent`；失败回滚临时状态；成功后仅 `triggerVServerReJoinForPlayer(source)` 重试发起者本人；不创建 User、不写绑定、不 attach。offline/yggd/floodgate 均支持 `withRegistrationName`。
- 缓存：`VelocityHyperZonePlayer` 会话级缓存（attach 写、断线清）；`userService` 无长期缓存；`LoginManager` 凭证/冲突集合按 channel/player 维护，断线清理。

## 6. 网络注入、反射与 vServer 细节

- **注入点**：`VelocityNetworkModule.install` 用 `VelocityInternalAccess` + `FuzzyLookup` 反射替换 `ConnectionManager` 的 `serverChannelInitializer`（客户端）与 `backendChannelInitializer`（后端）holder；`HZLServerChannelInitializer` 在 `"handler"` 前挂 `NettyLoginSessionHandler`、pipeline 末尾挂 `ServerLoginSuccessPacketReplacer`，并通过 `ListenerBoundEvent` 补注入既有 endpoint（`SeverChannelAcceptAdapter`），安装完成后立即调用一次 `retrofitExistingEndpoints()`（幂等）覆盖“监听端口先于模块安装绑定”的竞态。`HZLChannelInitializer` 实现 `BackendChannelHandlerRegistry`，`api.net.backendChannelHandlers` 暴露给模块（helper-chatsession 注册 `h2l_chat_session_killer`）；`HZLServerChannelInitializer` 通过 `api.net.clientChannelHandlers` 暴露客户端 handler 注册与 `deferLoginHandlerUntilActive()`（compat-raknet 调用它把登录处理器延迟到 `channelActive`，使 Raknetify2 的 `raknetify-velocity-event-listener` 排在 `h2l_login_handler` 之前）；同名 register 覆盖。`VelocityNet.UNSUPPORTED` 注册/延迟请求时抛 `UnsupportedOperationException`。
- **outpre 桥接**：`OutPreBackendBridge` 自建 `VelocityServerConnection` + 真实 Netty 连接（经包装后的 backend initializer）；阶段 `IDLE→CONNECTING→LOGIN→CONFIG→PLAY_READY`；`OutPreBridgePacketQueue` 按 requiredPhase 缓存/retain/release；`OutPreBackendBridgeSessionHandler` 直接应答 `LoginPluginMessagePacket`、丢弃 `UpsertPlayerInfoPacket`、处理 1.20.2 config ack 与 `StartUpdate/FinishedUpdate` 释放；`OutPreClientBridgeSessionHandler` 处理等待区聊天/命令输入与释放回 Velocity（`releaseToVelocity`）。forwarding 版本解析统一在 `util/ForwardingSupport.kt`（请求按 VarInt、响应跳过 32 字节签名后按 VarInt，兼容旧 1 字节）；outpre <1.20.2 把客户端 handler 设为 `StateRegistry.LOGIN` 的兼容性仍未实机验证。
- **反射/兼容**：`VelocityInternalAccess` 集中访问 `VelocityServer.cm`、`ConnectionManager.*`、`ConnectedPlayer.profile/connectionInFlight/connectedServer`、`VelocityServerConnection.connection`、`InitialLoginSessionHandler.inbound`、`LoginInboundConnection.*`、`PlayerDataForwarding.createForwardingData`、`MinecraftEncoder.setState` 等；`FuzzyLookup` 按候选名反射字段/构造器；`AsmReflectUtil`/`readVarInt`/`createPingSessionHandler`/`invokeInitChannel` 当前无生产调用。official vs CTD 由 `src/official/kotlin` / `src/ctd/kotlin` 的 `VelocityLoginCompatibilityProvider` 切换（CTD 额外 `playerRegistry.finalizeLogin`）。升级 Velocity/CTD 时这些字段/构造器是首要风险点；仓库无 `ref/` 源码，按 AGENT.MD §9 不得查 Gradle 缓存找源码。
- **`LimboVServer`**：`isLimboLoginServer(serverInfo)` 读取 `core` 配置的 `is-limbo-backend`、`mode`、`outpre.auth-label`（或 `auth-host:auth-port`）/`backend.fallback-auth-server`，与目标 server 名忽略大小写比较。helper-chatsession 内有一份重复实现（已 trim host，读取 `HZLConfigRegistry("core")`）。⚠️ 使用真实等待服/真实 outpre 认证服时需 `is-limbo-backend=false`，否则会跳过 `LoginProfilePacketReplacer` 档案替换；使用外部 limbo 时需关闭 `modules.backend-nanolimbo=false` 并自行监听 `auth-host:auth-port`。

## 7. 模块速查（完整细节见 [AGENT.DETAIL.md](AGENT.DETAIL.md) §7/§8）

| 模块 | 配置 / 表 | 核心要点与⚠️坑 |
|---|---|---|
| **auth-offline** | `auth-offline.toml`；`${prefix}offline_auth` | 7 条命令（`/register` 需 2 参数）；`plain/sha256/authme` 密码；邮箱恢复（LOG/SMTP，可重载）；TOTP；short session；`OfflineHyperZoneCredential`（`withRegistrationName` 仅 pending）；`/logout` 清会话 + `resetVerify` + 断线；配置注册 `HZLConfigRegistry` 并指纹热重载。⚠️ `/email` 恢复与连接名不一致仍失败；部分 TOTP/邮箱/session 行为需实机验证 |
| **auth-yggd** | `auth-yggd.toml` + `auth-yggd/*.toml`（非 `entry/`）；`${prefix}entry_<id>` | 凭证带登录方式（官方入口 `id=mojang` 或验证 URL `*.mojang.com` → 正版；其他入口取配置 `name` 作为皮肤站名）；`OpenStartAuth` 预启动协程验证；`LoginHandleRequest` claim `auth-yggd:waiting-area`；两批验证（首批 DB 命中 Entry，`first-batch-fallback` 可回退全量并发；首批失败不再向玩家发送中间提示；`total-timeout` 默认 10s）；entry `timeout/retry/retry-delay` 生效；`ProfileAuthenticatedEvent` 触发皮肤；`linkGroups`；`VServerJoinEvent` 重注册等待区上下文；**阻塞回落等待区的自动重派发（`source=onAuthServerJoined`）跳过重复验证**，`/hzl re`/`/rename` 的显式重派发仍重试；`withRegistrationName` 支持；显式解绑后 `YggdrasilUnbindGuard` 抑制 30 分钟内 `linkGroups` 自动绑回原 User（绑定/建档成功清除）。⚠️ 实机协议/重试时序待验证 |
| **auth-floodgate** | `auth-floodgate.toml`（⚠️ README 旧名 `floodgate-auth.conf`）；`${prefix}floodgate_auth` | 凭证默认登录方式“国际基岩版”，GN 标记 `hzl:client-type=netease` 覆盖为“网易基岩版”；`FloodgateSkinListener` 订阅 `SkinApplyEvent` + `skin_uploaded` 属性兜底，写代理档案 textures 并 fire `ProfileAuthenticatedEvent(entryId=floodgate)`；`OpenStartAuth`/`VerifyInitial` 识别记会话；`acceptInitialProfile` 确保登录期 `HyperZonePlayer`；`LoginHandleRequest` claim `auth-floodgate:primary` 同步 complete；**建档冲突时提交未绑定 `FloodgateHyperZoneCredential` 并保留会话**（`/rename` 重试用 `registrationName` 覆盖、`/bindcode use` 可绑定）；自动重派发（`source=onAuthServerJoined`）跳过重复 complete；`withRegistrationName`/`unbind` 支持；显式解绑后 `FloodgateAutoBindGuard` 抑制 30 分钟内按 Floodgate UUID 自动绑回原 User（绑定/建档成功清除）；`LoginProfileReplace` LAST 覆写；既有 XUID 绑定冲突显式 `bindingConflict`（不再静默 merge）；配置注册 `HZLConfigRegistry`。⚠️ Floodgate 真实注入顺序待实测 |
| **floodgate-gn** | `core.toml` → `modules.floodgate-gn`（默认 true） | 从 `auth-floodgate` 独立出来的 GeyserNetease 协作模块：客户端 channel handler 处理 `hzl:client-type`（netease → `FLOODGATE_NETEASE` / international → `FLOODGATE_INTERNATIONAL` 登录方式覆盖）与 `hzl:backend-route`（按行后端尝试列表）；无 GN 扩展时静默；无任何 GN 类依赖；`auth-floodgate` 的 `FloodgateHyperZoneCredential` 已移除 `netease` 字段 |
| **safe** | `safe.toml` | `PreLoginGuardListener`（MAX）顺序：用户名→auth-failure 冷却→IP 冷却→strict/全局→IP 限流→并发槽位；默认 全局 80/10s、IP 8/10s、并发 3、失败 4/300s→600s；`BypassGuardListener` 兜底 Floodgate/在线模式；仅 `INVALID_CREDENTIALS`/`TOTP_INVALID` 计入冷却；限流/冷却有界清理+加锁；并发槽位按 `channel.id().asLongText()` + 传入 `Channel` 由 guard 监听 `closeFuture` 自动释放、关闭残留自动 prune，同一连接重复预约幂等，IPv6 文本归一化；`BypassGuardListener` 关闭/断线清理；配置注册 `HZLConfigRegistry` 热重载；消息双 locale |
| **data-merge** | `data-merge/multilogin.toml`、`data-merge/authme.toml` | `/hzl-merge ml|am`（admin，异步单线程执行 + busy 互斥）；MultiLogin v3 → `hzl_user`/`in_game_profile`/`entry_*`/`floodgate_auth`；AuthMe → `offline_auth`（`$SHA$`/64hex）；AM 离线 UUID 按 `Locale.ROOT` 小写与 auth-offline 一致；ML entry 按渠道 UUID 匹配；whitelist 导出 `merge-ml-whitelist.txt`；目标表结构本地镜像（独立部署不依赖 auth 模块类），运行库含 h2/sqlite/mysql；每次迁移重读配置。⚠️ 无 dry-run；真实 schema/方言待实机验证 |
| **profile-skin** | `profile-skin.toml`；`skin_cache`/`skin_profile`（`api/db`） | yggd/Floodgate 的 `ProfileAuthenticatedEvent` → 模块转 `ProfileSkinPreprocessEvent` → 修复/缓存（MineSkin 默认 V2，支持 LEGACY_V1；URL 失败可重试 UPLOAD；`floodgate` 始终按受信任上游签名纹理处理）→ `ProfilePropertiesApplyEvent` 注入 textures → `UserAttachedEvent` 绑定 → `PlayerFinishConfigurationEvent` self replay（用 `loginSuccessIdentity`）。Floodgate 晚到（玩家已 attach）不刷聊天提示，改为 `ProfileSkinUpdateBroadcaster` 向已 attach 且已连目标服的在线玩家广播 `UpsertPlayerInfoPacket`/`LegacyPlayerListItemPacket`。缓存/绑定拆单表 repository + `ProfileSkinBindingService`；孤儿行启动清理 + 替换/解绑清理；未签名纹理仅会话 fallback；`onApply` 只读内存缓存（attach 阶段后台预取）。⚠️ 配置未注册热重载；README 多处过时 |
| **helper-chatsession** | `helper-chatsession.toml` | 后端 outbound 拦截 `CHAT_SESSION_UPDATE`（id 表 + 结构匹配，自学习，lifetime 256/4096 兜底）；仅在线玩家。配置注册 `HZLConfigRegistry`，`/hzl reload` 刷新内存表，`regenerate` 保留学习条目并同步快照；自学习/落盘加锁；单次 `evaluate` 避免重复解析/重复学习。⚠️ 结构启发式仍有误判可能；无 README/消息 |
| **backend-nanolimbo** | `backend-nanolimbo/settings.yml`（NanoLimbo YAML；outpre 下使用 core 的 auth-host/port）+ `backend-nanolimbo/forwarding.secret` | 内嵌 NanoLimbo 1.16.0（vendored 源码，支持 1.7～26.4）；仅 outpre 且 `modules.backend-nanolimbo=true` 时随插件启动；自动把 Velocity forwarding secret 写入数据目录，默认 `127.0.0.1:30066` + `MODERN` forwarding + `NIO`；默认等待区展示为中文提示（标题/副标题/BossBar/动作栏/页眉页脚，`playerList.username=WaitingArea`；**`joinMessage.enable=false`**，等待区说明统一由 HZL `player.enter-waiting-area` 发送以免重复）；`/hzl-limbo status|start|stop|restart|connections`（`/hzllimbo`）；`restart` 重载 `settings.yml`；管理命令消息走 i18n；split 插件 `hzl-backend-nanolimbo` 与内置互斥。⚠️ 真实客户端 1.13～26.4 握手/转发需实机验证；无 HZL 配置模型（不参与 `/hzl reload`） |
| **ipjoin-broadcast** | `ipjoin-broadcast.toml`（`cache.ttl-seconds`/`location.format`/`location.fields`）；`messages/ipjoin-broadcast/*` | 监听 `GameAreaEnterEvent`（进入游戏区，不在等待区触发），异步请求固定 `https://uapis.cn/api/v1/network/ipinfo?ip={ip}`（3s 超时）；成功按 IP 缓存（默认 86400s，0 关闭）；`location.format` + `location.fields`（JSON 路径）格式化；失败/无 IP 后台 warning 并以本地化“未知”广播；只发给已 attach 的游戏区玩家；按 UUID 去重（断线清理，重连重新广播但复用缓存）；`/hzl reload` 刷新配置并清空缓存；消息走 `messages/ipjoin-broadcast/{zh_cn,en_us}.toml`（MiniMessage `<player>/<ip>/<location>/<login-method>`；登录方式按接收者语言渲染：正版/皮肤站 `name`/国际基岩版/网易基岩版/离线登录/未知，`login-method-*` 键缺省会报错需覆盖消息文件）。⚠️ 会向第三方发送玩家 IP；`GameAreaEnterEvent` 为提示性事件（不保证严格唯一/完整） |
| **compat-raknet** | `compat-raknet.toml`（`enabled`/`defer-login-handler`/`debug`） | 仅安装 `raknetify` 时由内置 `requiredPluginIds` 启用（split 插件 `PostOrder.LAST` 检查 `hyperzonelogin`/`raknetify`/核心 `modules.compat-raknet`）；`enabled && defer-login-handler` 为 true 时调用 `api.net.clientChannelHandlers.deferLoginHandlerUntilActive(true)`，使 HZL 登录处理器延迟到 `channelActive` 插入到 Raknetify2 监听器之后；`/hzl reload` 动态更新开关（仅影响新连接）；`RaknetPipelineCompatHandler` 仅做顺序诊断（不修改 pipeline）；配置注册 `HZLConfigRegistry`；无玩家消息。⚠️ 真实 Raknetify2 环境待实机验证 |

**新认证模块 checklist**：`compileOnly(:api)` + velocity-api；`HyperSubModule.register(api)` 中 `credentialChannelRegistry.registerChannel(id)`、`copyBundledLocales`、建表 + `TableSchemaEvent`、注册 `UserMergeHandler`、监听 `OpenPreLoginEvent`/`OpenStartAuthEvent`/`VerifyInitialGameProfileEvent`/`LoginHandleRequestEvent`/`InGameProfileLookupEvent`/`AuthenticationFailureEvent`；实现 `HyperZoneCredential`（含 `withRegistrationName`、`unbind`）；成功返回 `LoginHandleResult.success(credential)` 或手动 `HyperZoneCredentialFlowProvider.get().submitCredential + overVerify`；内置需 `EmbeddedModuleRegistry` spec + `ModulesConfig` 开关；消息/注释走统一服务与 `messages/<ns>/{en_us,zh_cn}.toml`、`config-comments/<ns>/*`；失败给下一步引导（详见 `AGENT.DETAIL.md` §7.4）。

## 8. 配置、消息与数据目录

### 8.1 数据目录布局（`plugins/hyperzonelogin/`）

| 路径 | 说明 |
|---|---|
| `start.toml` | `language`(zh_cn)、`ready`(false，必须 true 才启动)；不受 i18n 影响 |
| `core.toml` | `CoreConfig`：`database`/`remap`/`misc`（空）/`debug`/`modules`/`vServer`/`messages` |
| `messages/{en_us,zh_cn}.toml`、`messages/<ns>/*.toml` | 核心/模块消息（模块注册时复制，不覆盖已有） |
| `config-comments/{en_us,zh_cn}.toml`、`config-comments/<ns>/*` | 配置注释翻译 |
| `auth-offline.toml`、`auth-yggd.toml`、`auth-yggd/*.toml`、`auth-floodgate.toml`、`safe.toml`、`profile-skin.toml`、`helper-chatsession.toml`、`compat-raknet.toml`、`ipjoin-broadcast.toml` | 各模块 TOML 配置（数据目录根，除 `auth-yggd/*.toml`、`data-merge/`） |
| `backend-nanolimbo/{settings.yml,forwarding.secret}` | 内嵌 NanoLimbo 配置（YAML）与自动同步的 Velocity forwarding secret |
| `data-merge/{multilogin.toml,authme.toml,merge-ml.log,merge-am.log}` | data-merge 配置/日志 |
| `libs/`、`data/hyperzone_login.db` | 运行库缓存（bStats 重定位在 `libs/relocated/group-org.bstats/`）、默认 SQLite |

> 所有配置文件、消息与注释翻译资源均为 **TOML**。旧版 `.conf`（HOCON）文件在首次读取时自动迁移为同名 `.toml` 并备份为 `.conf.bak`；迁移失败时保留旧文件并告警。

### 8.2 `core.toml` 主要键

> 下表按生成的 TOML 路径书写；Configurate 会把 Java 字段名转为 kebab-case（如 `vServer` → `[v-server]`、`bindingCode` → `[binding-code]`）。

| 键 | 默认 | 说明 |
|---|---|---|
| `database.type` | `SQLITE` | `SQLITE`/`MYSQL`/`MARIADB`；`H2` 抛错；其他回退 SQLite |
| `database.sqlite.path` | `data/hyperzone_login.db` | 相对数据目录 |
| `database.mysql/mariadb.*` | localhost:3306 / hyperzone_login / root / password / driver | 连接参数 |
| `database.table-prefix` | `hz_` | 表名前缀 |
| `database.pool.*` | 10 / 2 / 30000 / 600000 / 1800000 ms | Hikari 池 |
| `remap.prefix` | `HyperZone` | 默认 UUID 命名空间（填 `OfflinePlayer` 贴近离线标准） |
| `remap.use-hzl-uuid-as-default-identity` | `true` | 新建 User 初始 IGP 是否固定用 `defaultGameUuid(name)` |
| `debug.log.{general,out-pre-trace,backend-compat,network-rewrite}` | false | 调试日志 |
| `debug.slow-test.enabled` | false | 额外注册 `/over`；屏蔽模块直接调用 `overVerify`（`BLOCKED_BY_SLOW_TEST`），仅 `/over` 可触发最终验证 |
| `modules.{auth-floodgate,auth-offline,auth-yggd,safe,profile-skin,data-merge,helper-chat-session,backend-nanolimbo,compat-raknet,ipjoin-broadcast}` | true,true,true,true,true,**false**,true,true,true,true | 内置模块开关（独立 split 插件不读）；`compat-raknet` 还需 `raknetify` 存在；`backend-nanolimbo` 仅 outpre 生效；`ipjoin-broadcast` 默认开启（会访问 uapis.cn） |
| `v-server.mode` | `outpre` | `outpre`/`backend`；`auto`/`limbo`/空 → 警告回退 `backend` |
| `v-server.remember-requested-server-during-auth` | `true` | 认证期间记住目标服 |
| `v-server.is-limbo-backend` | `true` | 登录服是否为 limbo（内嵌 NanoLimbo 或其他 limbo；真实等待服/真实认证服必须 false） |
| `v-server.backend.fallback-auth-server` | `lobby` | backend 等待服名 |
| `v-server.backend.{enable-player-info-compensation,enable-profile-compensation,enable-name-hot-change,enable-uuid-hot-change}` | true,true,true,false | backend 兼容/补偿开关 |
| `v-server.outpre.{auth-label,auth-host,auth-port}` | `outpre-auth`,`127.0.0.1`,30066 | 认证服逻辑名/直连地址（`init()` 自动注册虚拟 server） |
| `v-server.outpre.{presented-host,presented-port,presented-player-ip}` | `""`,-1,`""` | 桥接暴露连接信息（`presented-player-ip` 经 `resolveForwardedPlayerIp` 生效） |
| `v-server.outpre.struck-online-mode` | `true` | 在线玩家走阻塞认证（struck） |
| `messages.{default-locale,fallback-locale,use-client-locale}` | `zh_cn`,`en_us`,true | i18n |
| `binding-code.expire-minutes` | `0` | 绑定码有效期（分钟）；`<= 0` 永不过期 |

✅ 注释覆盖：核心与各模块的 `@Comment` 键均已在 `config-comments/<ns>/{zh_cn,en_us}.toml` 中提供中英翻译（含新增 `ipjoin-broadcast`）；`v-server.backend`/`v-server.outpre` 表头注释已补齐。⚠️ 部分 README 仍有其他旧描述（详见 `AGENT.DETAIL.md` §13.3）。

### 8.3 配置系统与消息系统

- `ConfigLoader.loadConfig<T>`（api）：**TOML** + Configurate ObjectMapper（Kotlin data class）。`TomlNodeCodec` 基于 `tomlj` 2.2.0 负责 TOML ↔ `CommentedConfigurationNode` 转换并保留 `#` 注释/表结构；`ConfigLoader` 负责文件头、注释翻译（`ConfigCommentTranslatorProvider`）、schema 比对告警与旧版 `.conf`（HOCON）自动迁移（写入同名 `.toml`，旧文件重命名为 `.conf.bak`）；首次/虚拟节点写入默认值与注释；`HZLConfig.set/regenerate` 同样保持 TOML 注释与格式；反序列化失败回退默认对象。`@Comment("config.xxx")` 的值是**注释翻译 key**，不是 TOML 路径。
- `HZLConfig<T>`（api/config）：构造时把默认对象序列化并遍历注释得到 `Comment id → keyPath`；`open fun reload()` 允许模块覆写以同步运行时快照；`get/set/contains/reload/regenerate`；`HZLConfigRegistry` 按名称注册（`core`、`safe`、`auth-offline`、`auth-yggd`、`auth-floodgate`、`helper-chatsession`、`compat-raknet`、`ipjoin-broadcast` 等；`backend-nanolimbo` 的 `settings.yml` 为独立 YAML，不注册）；`/hzl reload` 调 `reloadAll()`，`/hzl config regenerate` → `regenerateAll()`（保留旧值、补默认、删多余键）。`profile-skin` 未注册；`data-merge` 每次迁移重读。
- `MessageService`：`load` 创建 `messages/`、复制内置 `en_us`/`zh_cn`（不覆盖已有）、扫描 `messages/**/*.toml` 按 locale 合并；渲染 locale 链：客户端 locale（`use-client-locale` 时读取 `Player.getEffectiveLocale/getPlayerSettings`；**客户端未发送 ClientSettings 前 Velocity 默认设置是 `en_us`，必须用 `hasSentPlayerSettings()` 拦截并回退 `defaultLocale`**，避免中文服登录阶段发出英文提示）→ `defaultLocale` → `fallbackLocale` → `en_us`；MiniMessage 模板 + `HyperZoneMessagePlaceholder`（`text`/`component`）；缺失 key 每个 `${locale}:${key}` 只 warn 一次并返回 `<red>Missing message:</red> <white>key</white>`。无硬编码 fallback（AGENT.MD §8.1.1）。模块 helper 用 `HyperZoneMessageServiceProvider.get()`；`HyperZoneModuleMessageResources.copyBundledLocales(dataDir, ns, classLoader, locales=[en_us, zh_cn])` 复制 messages/config-comments 并 reload。
- 全仓资源仅 `en_us`/`zh_cn`（维护者已移除 ru；AGENT.MD §8.1 按双 locale 执行）；floodgate/backend-nanolimbo/safe 等已按 `CommandSource?` 渲染玩家 locale，auth-offline 仍有少量按名渲染入口需实机核对。

## 9. 命令与权限速查

| 命令 | 来源 | 权限/限制 | 作用 |
|---|---|---|---|
| `/hzl` | 核心 `HyperZoneLoginCommand` | — | 用法 |
| `/hzl reload` | 核心 | `hyperzonelogin.admin` | 重载 core 配置 + 所有已注册模块配置 + 消息 + slow-test 命令 |
| `/hzl config regenerate` | 核心 | `hyperzonelogin.admin` | 重生成所有已注册 `HZLConfig` |
| `/hzl re` | 核心 | 玩家 | 重新触发认证（outpre 等待区内重新 dispatch；backend 重新 hold；已 attach 提示已认证） |
| `/hzl uuid` | 核心 | admin + 玩家 | 显示 proxy/session/user/凭证信息（含 `verified`/`waiting_area`） |
| `/hzl bindcode [generate]` / `use <code>` | 核心 | 玩家（生成需已 attach） | 绑定码生成/使用（已 attach 时合并到目标 User） |
| `/hzl user [list]` / `use <target>` | 核心 | 玩家（已 attach） | 列出/切换活动 InGameProfile（序号/UUID/名称） |
| `/hzl sync [userUUID]` | 核心 | `hyperzonelogin.admin` | 通过 `InGameProfileLookupEvent` 反向补全 IGP |
| `/rename <name>` | 核心 | 玩家（等待区、未 attach、存在待建档上下文） | 仅改会话 `registrationName` + fire `LoginRenameEvent` + 仅重试本人；不建 User/不写绑定/不 attach |
| `/bindcode`（`/bcode`）、`/unbind`（`/unlink`） | 核心 | 玩家 | 同 `/hzl` 对应子命令 / 解绑当前渠道并踢出 |
| `/exit` | 核心 `ExitVServerCommand` | 玩家（等待区） | 退出等待区（回目标服/断开） |
| `/over` | 核心（仅 `debug.slow-test.enabled` 注册） | 玩家 | 直接 `overVerify` |
| `/login`(`l`) `/register`(`reg`，2 参数) `/changepassword`(`cpass`/`changepass`) `/logout` `/unregister`(`delaccount`) `/email`(`mail`) `/totp`(`2fa`) | auth-offline | 玩家 | 见 §7 |
| `/hzl-merge ml|am` | data-merge | `hyperzonelogin.admin` | 迁移 MultiLogin / AuthMe 数据 |
| `/hzl-limbo [status|start|stop|restart|connections]`（`/hzllimbo`） | backend-nanolimbo | `hyperzonelogin.admin` | 管理内嵌 NanoLimbo 等待区 |
| `/codecgen` | paper | `hzl.codecgen`（op） | 导出 registry codec/tags |

## 10. 开发指南（常见任务）

- **改登录流程/放行**：读 §4 与 AGENT.MD §1-§6；改 `LoginManager`、`OutPreVServerAuth`+`outpre/session/*`、`BackendAuthHoldListener`、`UnAttachedPlayerListener`；保持“认证通过+attach”门槛与 `loginSuccessIdentity` 一致性；区域事件不得当强逻辑。
- **新增认证模块**：见 §7 checklist；遵守 Credential/User/IGP 边界、i18n 无 fallback、失败提示下一步、`UnsupportedOperationException`。
- **新增功能模块**：实现 `HyperSubModule`；消息用 `HyperZoneMessageServiceProvider.get()`；网络包用 `api.net.backendChannelHandlers`（客户端 pipeline 用 `api.net.clientChannelHandlers`）；DB 用 `api.databaseManager` + 模块自己的表；内置需在 `EmbeddedModuleRegistry` 加 spec + `ModulesConfig` 加开关 + `registerConfiguredEmbeddedModules` 调用。
- **新增事件**：放 `api/event/<domain>/`；需等待用 `@AwaitingEvent`；核心触发点 `fire(...).join()`/`then...`；在 §4.9 登记。
- **新增配置**：对应 `@ConfigSerializable` 类加字段 + `@Comment("config.xxx")`；在 `config-comments/<ns>/{zh_cn,en_us}.toml` 补翻译；配置文件统一为 TOML（`ConfigLoader` 自动生成带注释的表结构）；需跨模块/热重载则注册 `HZLConfig` 到 `HZLConfigRegistry`，读取处取最新值；需要同步内存快照时覆写 `HZLConfig.reload()`（`/hzl reload` 会调用 `reloadAll()`）。
- **新增消息**：`MessageKeys` 加 key（核心）或模块 helper；在 `messages/<ns>/{zh_cn,en_us}.toml` 同步加（TOML 表结构）；用 `render/send`；禁止硬编码 fallback。
- **新增 DB 表/字段**：核心表 `api/db/table`，模块表放模块 `api/db`；helper 只单表 CRUD；跨表编排在 service；旧库迁移放 `velocity/database/migration`；建表用 `SchemaUtils.create` 或 `TableSchemaManager`；注意前缀；`data-merge` 独立部署镜像表需同步。
- **改 `/rename`**：保持 AGENT.MD §3 边界（等待区/未 attach/待建档上下文）；改临时 `registrationName` + `LoginRenameEvent` + 仅重试发起者；不得引入 create/bind/attach 或改写已落库绑定；改后需覆盖 offline/yggd/floodgate 的 `withRegistrationName`。
- **改 `/bindcode` / `/unbind`**：业务在 `UserBindingCodeService`/`UserUnbindService`；`BindingCodeStore` + `BindingCodeDatabaseHelper`；`/unbind` 边界不可突破；加过期需在 service 显式判 `created_at`。
- **改等待区/vServer**：实现 `HyperZoneVServerAdapter`；接入 `HyperZoneLoginMain` 适配器选择；注意 `needsBackend*Compat` 标志、`getRegisteredVServer`/`isPlayerInWaitingArea` 契约与 `UnAttachedPlayerListener`。
- **改皮肤**：`ProfileSkinService`（预处理/缓存/修复/注入）、`ProfileSkinSelfReplayService`（必须用 `loginSuccessIdentity`）、`ProfileSkinConfig`、两张表；支持更多认证渠道需扩展 `ProfileAuthenticatedEvent` 触发点；切 MineSkin v2 需同步端点/请求体/解析/README。
- **改 limbo 协议**：内嵌 NanoLimbo 使用 vendored 源码 `subplugin/backend-nanolimbo/NanoLimbo/`（当前 1.16.0，支持 1.7～26.4）；升级时同步替换 `NanoLimbo/src/main`、保留 `LimboServer` 非 final、`Log` 改 slf4j（不依赖 logback）、`BuildConfig.LIMBO_VERSION`；默认 `settings.yml` 在模块资源中，`HyperZoneLimboServer` 负责内嵌生命周期。`paper` 导出工具保留用于协议研究。
- **改构建/依赖**：`build.gradle.kts`、`gradle/libs.versions.toml`、模块 `build.gradle.kts`、`buildSrc`、`HyperZoneLoginBootstrap`；CTD 构建必须独立 JVM。
- **调试**：`core.toml` `debug.log.*`、`debug.slow-test.enabled`；模块 `debug` 开关；`/hzl uuid`、`/hzl-limbo status`。模块细节见 §7 与 `AGENT.DETAIL.md`。

## 11. 已知偏差、坑与待验证项（完整清单见 AGENT.DETAIL.md §13）

> 2026-12-16 在完全权限环境下完成一轮风险修复并跑通模块单测；以下为修复后的真实状态（单测/静态验证通过，标“待实机”的仍需真实 Velocity/CTD/外部服务验证）。

### 11.1 规范 vs 实现（AGENT.MD 重点差异）

1. ✅ `/rename` 已按 AGENT.MD §3 重构：仅等待区/未 attach/存在待建档上下文/通过 `getCreateBlockedReason` 校验；只更新会话 `registrationName` 与待建档凭证、fire `LoginRenameEvent`、仅重试发起者本人；不创建 User、不写绑定、不 attach；失败回滚临时状态。
2. ✅ `HyperZoneCredential`：AGENT.MD 已同步为 `withRegistrationName(new): HyperZoneCredential`（默认抛 `UnsupportedOperationException`，不再用 null 静默表示不支持）；offline/yggd/floodgate 均已实现。
3. ✅ 三语资源：按维护者决定（`0b8767e` 移除俄语）仅保留 `en_us`/`zh_cn`；AGENT.MD §8.1 已同步为双 locale。
4. ✅ i18n 兜底：`UserBindingCodeService`、`LoginVerifyListener`、`MergeMessages.failed`、`SafeMessages`、`NanoLimboMessages`、backend/outpre 失败提示等已改为消息 key；`MergeMessages`/`NanoLimboMessages`/`SafeMessages` 补齐双 locale 键覆盖测试。
5. ✅ 单一职责/upsert：`FloodgateAuthRepository` 拆显式 create/update；`MergeUserWriter` 拆 `findProfileIdByUuid`/`findProfileIdByNameLower`；profile-skin 拆单表 repository + `ProfileSkinBindingService`；yggd 准备阶段只读、`commitPreparedAuth` 提交点显式写库；`EntryDatabaseHelper` 不再同 pid 改 name。
6. ⚠️ profile-skin 表已迁至 `profile-skin/api/db`；`data-merge` 独立部署在 `merge/api/db` 镜像 auth 模块表结构（改表需同步）。

### 11.2 已修复风险（本轮，均有单测/编译验证；标注待实机的除外）

- **Floodgate**：`acceptInitialProfile` 确保登录期 `HyperZonePlayer`（`create(channel,name,uuid,true)`），失败返回 `Failed`；`complete` 显式处理既有 XUID 绑定冲突（`bindingConflict`，不再静默 merge）；`/rename`/`/bindcode use` 可用。
- **等待区重派发/语言/Floodgate 冲突修复（2026-12-20）**：`AuthListener`/`FloodgateVServerAuthListener` 记录 `attemptedChannels`，阻塞认证回落等待区后的自动重派发（`source=onAuthServerJoined`）不再重复执行 Yggdrasil 验证 / Floodgate complete，消除重复提示与“Yggdrasil 已通过又提示所有入口失败”的矛盾结果（`/rename`、`/hzl re` 的 `outpre-rejoin`/`backend-auth-hold` 仍正常重试）；`MessageService` 客户端语言解析增加 `hasSentPlayerSettings()` 门禁，未收到 ClientSettings 前回退服务端 `defaultLocale`，修复登录阶段 `auth-succeeded`/`profile-skin`/`verified-unbound` 等误发 `en_us`；Floodgate 建档冲突改为提交未绑定凭证并保留会话（`/rename`、`/bindcode use` 真正可用），`complete` 读取 `registrationName` 使改名生效；`/rename` 区分“无待建档凭证”（新 `rename.no-credentials`）与“多个/冲突凭证”，`/bindcode use` 无凭证提示补充 Floodgate/离线说明。
- **绑定码绑定后身份一致性（2026-12-20）**：等待区 `/bindcode use` 绑定到已有档案时，attach 后活动 IGP 可能不同于客户端已收到的 `loginSuccessIdentity`，导致客户端/后端实体 UUID 不一致（tab 同名双条目、旁观无法穿墙）。新增 API `ResolveLoginSuccessIdentityEvent`（桥接 success 前预解析，auth-offline 监听已绑定离线账号按登录名查 `offline_auth` → 活动 IGP）与 `LoginSuccessIdentityHintRegistry`（重连前记录原登录 UUID→目标 IGP 的 5 分钟提示，覆盖离线 `/rename` 等无法按原名查绑定的场景；`OfflineAuthService` 登录名未注册时回退 `loginSuccessIdentity.name`）；`OutPreVServerAuth.hasLoginSuccessIdentityMismatch/shouldReconnectForIdentityMismatch/reconnectForIdentityMismatch` 在 `finishVerifiedFlow` 拦截不一致并提示 `player.identity-changed-reconnect` 后断开重连（在线需 struck；离线重连后预解析；15s 防循环）；`PlayerGameModeTracker`（API）+ `ClientGameModeTrackerHandler`（客户端出站观察 JoinGame/Respawn/UpsertPlayerInfo 的 gameMode）供 `ProfileSkinSelfReplayService`（`PlayerFinishConfigurationEvent` 延迟 100ms 重放）与 `ProfileSkinUpdateBroadcaster` 写入真实 gameMode，避免 ADD_PLAYER 默认 0 覆盖旁观模式；在线 `/bindcode use` 合并（`mergeAttachedUser`）后会话保持合并前当前 IGP，避免缓存切到目标活动 IGP 造成代理/后端不一致；tests +13（`ClientGameModeTrackerHandlerTest` 3、`OutPreIdentityMismatchTest` 4、`OfflineLoginIdentityResolveListenerTest` 3、`LoginSuccessIdentityHintRegistryTest` 3；broadcaster 测试补 gameMode 断言）。
- **ipjoin-broadcast（内置独立插件）**：将 `/home/kyle/Development/ipjoin-broadcast` 的进服 IP 归属地广播内置为 `subplugin/ipjoin-broadcast`（独立模块，支持 monolith 内嵌与 split 插件 `hzl-ipjoin-broadcast`）；监听 `GameAreaEnterEvent`（不会在等待区触发），异步查询 uapis.cn（3s 超时、失败/无 IP 本地化“未知”）、IP 缓存（默认 86400s、`0` 关闭、`/hzl reload` 清空）、`location.format` + `location.fields` JSON 路径格式化；只广播给已 attach 的游戏区玩家，按 UUID 去重（断连清理）；消息/注释/配置注册/`/hzl reload` 与 `modules.ipjoin-broadcast` 开关齐备；2026-12-20 增加 `<login-method>` 登录方式展示（见 §11.2）；tests 25 例。
- **登录方式展示与 GN 协作（2026-12-20）**：API 新增 `HyperZoneLoginMethod`/`HyperZoneLoginMethodKind`（YGGDRASIL_OFFICIAL/YGGDRASIL_SKIN_SITE/FLOODGATE_INTERNATIONAL/FLOODGATE_NETEASE/OFFLINE）；`HyperZoneCredential.loginMethod` 默认 null，`HyperZonePlayer.loginMethod` 优先运行时覆盖（`updateLoginMethod`）否则取提交凭证；Yggdrasil 凭证按入口配置算官方/皮肤站名，Floodgate 默认国际基岩版，离线固定离线登录；核心 `ClientTypeMarkerHandler`（客户端 pipeline，登录处理器之前）观察 `hzl:client-type` 插件消息（`netease`/`international`）并更新当前玩家覆盖值；GN 扩展 `ClientTypeMarkerTranslator` 包装 `JavaLoginFinishedTranslator`，网易会话在 CONFIGURATION 阶段发送 `hzl:client-type=netease`；ipjoin 广播模板/消息新增 `login-method-*` 与 `<login-method>`。2026-12-22 同步 GN 1.15.1（`dist/GeyserNeteaseExtension.jar` 3,669,046 字节，SHA256 `30d79922…`）：适配 Geyser 2.12.2 / 网易 3.10 / 基岩版 1.21.130 / 协议 898（仅 v898），配置 v2（`server-address` 必填真实地址），移除 ZLog 与旧协议 codec；1.15.1 增加 4D/persona 皮肤跳过 `hzl:skin`、锻造台配方/鞘翅/新方块回退/死亡音效去重等修复；HZL 的 `hzl:client-type` / `hzl:skin` 协作接口不变，迁移包已同步新 GN jar 与说明。
- **floodgate-gn 独立与后端尝试列表覆盖（2026-12-23）**：`subplugin/floodgate-gn` 新模块（`EmbeddedModuleRegistry.floodgateGn` / `ModulesConfig.floodgateGn` / 独立 split 插件 `hzl-floodgate-gn`）；核心 `ClientTypeMarkerHandler` 删除并迁移为 `FloodgateGnClientHandler`（`api.net.clientChannelHandlers` 注册），继续处理 `hzl:client-type` 与 `hzl:backend-route`；`FloodgateHyperZoneCredential` 移除 `netease` 参数。后端尝试列表覆盖分散在各自登录方式配置中：auth-yggd 每个 entry 的 `[backend-attempt-list]`（enabled/servers）、`auth-floodgate.toml`（国际基岩版）、`floodgate-gn.toml`（网易基岩版）、`auth-offline.toml`（离线）各自有独立开关与列表；`BackendAttemptListOverrideRegistry`（API）注册按登录方式的 provider，`BackendAttemptListOverride` 解析；`VelocityServerSelectionUtil.resolveVelocityInitialTargetServerName` 优先取该登录方式首个有效 server；`OutPreAuthSessionHandler.connectToReleasedTarget` 使用其列表作为完整尝试顺序（disabled 时跳过 `hzl:backend-route` 回退，使用原 Velocity 列表）。
- **皮肤应用优化（2026-12-22）**：`ProfileSkinReadinessRegistry`（API）按 `loginIdentity.uuid` 记录 `hzl:skin` 的 RECEIVED/COMPLETED/FAILED；`NetEaseSkinChannelHandler` 收到合法原始包即 markReceived。核心 `OutPreVServerAuth.runWhenFloodgateSkinReady` 用 `decideSkinWait`：普通 Floodgate 最多等 2s，代理身份与登录身份不同的 Floodgate 只等 500ms 宽限；网易登录未收到 `hzl:skin` 只等 1.2s（persona/无皮肤不白等），收到后等 MineSkin 最长 6s，FAILED 立即放行（不再按 active UUID == loginIdentity 跳过）；`ProfileSkinUpdateBroadcaster.broadcastSkinUpdate` 返回 Boolean（是否已写代理档案），`ProfileSkinService` 的晚到/原始皮肤广播改为 pending 状态 + 500/1500/3000/5000ms 重试并监听 `GameAreaEnterEvent`/`PlayerFinishConfigurationEvent`/`UserAttachedEvent`，成功后 markCompleted；`ProfileSkinSelfReplayService.replaySelf` 在完成且已 PLAY 时补一次本人回放；`MineSkinClient` 对 408/429/5xx/IOException 自动重试一次（优先 Retry-After / rateLimit.delay.millis，延迟 500–3000ms）。测试：`ProfileSkinReadinessRegistryTest` 2、`OutPreSkinWaitTest` 5、`ProfileSkinUpdateBroadcasterTest` +1、`ProfileSkinServiceNetEaseRawTest` +2、`MineSkinRetryPolicyTest` +2；全量 372 tests。
- **脱离 GN 独立运行（2026-12-22 检查）**：HZL 无任何 GeyserNetease 类/插件依赖（仅注释提及）；GN 只通过两个可选自定义负载协作：`hzl:client-type`（无则登录方式保持凭证默认，Floodgate 国际基岩版）与 `hzl:skin`（无则 `ProfileSkinReadinessRegistry` 无状态，核心皮肤等待退化为原 Floodgate 2s、非 Floodgate 不等待）。无 GN 时 `ClientTypeMarkerHandler`/`NetEaseSkinChannelHandler` 正常挂载但不触发，认证、绑定、皮肤缓存/Floodgate 皮肤等全部功能不受影响；vc-runtest 在无 GN 扩展的 classpath 下启动通过。
- **基岩版皮肤方案 A+B（2026-12-20）**：Floodgate API 升级 `2.2.5-SNAPSHOT`（根构建补 `repo.opencollab.dev/maven-releases`）；A：`ProfilePropertiesApplySupport` 合并代理玩家已有属性，`FloodgateSkinListener` 订阅 Floodgate `SkinApplyEvent`、兜底读取 `skin_uploaded` 属性，写入代理档案 `textures` 并 fire `ProfileAuthenticatedEvent(entryId=floodgate)`，outpre 放行前 `runWhenFloodgateSkinReady` 最多等 2s；B：`profile-skin` 将 `floodgate` 视为受信任上游签名纹理（不走 MineSkin，默认 trusted entries 加 floodgate），缓存/注入/self replay 复用，玩家已 attach 的晚到皮肤走 `ProfileSkinUpdateBroadcaster` 刷新在线玩家；迁移包同步 `profile-skin.toml` 与消息文件。
- **Yggdrasil**：首批失败可回退全量批次（`first-batch-fallback`），且多入口场景下首批（其他入口）失败不再向玩家发送提示（避免出现在绑定/改名引导之后）；失败原因文案去除 `<detail>/<details>/<entry>/<status>/<count>` 等英文/技术细节，仅保留中文原因与下一步；`UUID 冲突` 等玩家文案改为“身份冲突”；`VServerJoinEvent` 重注册等待区上下文；`LoginHandleRequest` 无缓存/无进行中任务时重试（`/hzl re`、`/rename` 后可恢复）；`total-timeout` 默认 10s 低于 dispatch 12s；entry `timeout/retry/retry-delay` 已读取；协程异常兜底为 `AuthTaskFailed`；准备阶段只读，提交点 `commitPreparedAuth` 显式建 User/写 entry；`withRegistrationName` 支持。
- **auth-offline**：host 匹配修正；null UUID 仅 `zero=true` 才判离线；`/logout` 清理会话并 `resetVerify`/断线；`resolveEntryByPlayer` 对待绑定凭证不再按名称回退；pending registration 支持 `/rename`；配置热重载（`HZLConfigRegistry` + 指纹）；邮箱发送器可重载；消息/注释补齐。
- **backend**：`BackendRuntimeProfileCompensator.isRegisteredInProxy` 修正为 UUID/名称任一命中；`BackendAuthHoldListener` 失败提示 i18n；`onDisable` 关闭 DB/执行器。
- **outpre**：`/hzl re` 在等待区可重新 dispatch；阻塞认证失败回落等待区后会再次 dispatch；`presented-player-ip` 用于转发 IP；bridge/replacer forwarding 版本解析统一到 `ForwardingSupport`（兼容 1 字节与 VarInt）；`LoginProfilePacketReplacer`/`ServerLoginSuccessPacketReplacer` 异常时仍转发原包并退役；`ServerboundCookieResponsePacket` 处理 `CookieReceiveEvent` 结果；网络注入安装后补装既有 endpoint（幂等）。
- **profile-skin**：`skin_cache` 拆单表 CRUD + 绑定服务；孤儿缓存启动清理与替换/解绑清理（可复用来源缓存按保留期淘汰）；`insert` 失败不再绑定假 skinId；未签名纹理不落正式缓存（仅会话内 fallback）；MineSkin 默认 V2 并支持 V2/LEGACY_V1 请求/响应与 URL→UPLOAD 重试；`onApply` 只读内存缓存（attach 阶段后台预取）；self replay 使用 `loginSuccessIdentity`。
- **safe**：限流/冷却状态加锁并周期清理 + 容量上限；并发槽位按 channel 幂等预约/释放；修复同 IP 并发限制残留/误判：`IpConcurrentOnlineGuard` 接收 `Channel` 自动监听 `closeFuture` 释放并在计数前清理已关闭连接，同一 channel/channelId 重复预约幂等（不再因 IP 文本差异误拒），channelId 改用 `asLongText()`，IPv6 地址归一化；`BypassGuardListener` 补充 `closeFuture` 清理并容错 `DisconnectEvent` 取 channel；`PreLoginGuardListener` 传入 channel；配置热重载；消息双 locale。
- **data-merge**：AM 离线 UUID 与 auth-offline 一致（`Locale.ROOT` 小写）；ML entry 按 UUID 匹配（不按 name 覆盖）；whitelist 导出 `merge-ml-whitelist.txt` 并汇总；`/hzl-merge` 异步 + busy 互斥 + 失败原因 i18n；目标表结构本地镜像（独立部署不依赖 auth 模块类）；补齐 sqlite/mysql/h2 驱动；`SchemaUtils.create` 替代弃用 API；配置每次迁移重读。
- **helper-chatsession**：`/hzl reload` 通过 `HZLConfigRegistry.reloadAll()` + 覆写 `HZLConfig.reload()` 刷新内存表；`/hzl config regenerate` 保留学习条目并同步快照；自学习/落盘加锁；匹配改为单次 `evaluate`，避免重复解析与重复学习副作用；保留 256/4096 兜底退役。
- **backend-nanolimbo（内嵌 NanoLimbo）**：删除旧 `backend-hzlimbo`；vendored NanoLimbo 1.16.0 源码（支持 1.7～26.4，含 1.13～最新），`LimboServer` 允许子类化、`Log` 改 slf4j 无 logback；`HyperZoneLimboServer` 提供幂等 start/stop/restart、绑定地址与连接快照；`NanoLimboSubModule` 自动写 Velocity forwarding secret 并启动、`/hzl-limbo` 管理命令、`ProxyShutdownEvent` 停止；仅 outpre + `modules.backend-nanolimbo=true` 时由核心内嵌加载，split 插件 `hzl-backend-nanolimbo` 互斥；新增内嵌服务器启动/重启单测 2 例。
- **Raknetify2 兼容（compat-raknet）**：新增 `compat-raknet` 内置/split 模块与 `api.net.clientChannelHandlers`；`compat-raknet.toml` 提供 `enabled`、`defer-login-handler`、`debug`（`/hzl reload` 动态生效，仅影响新连接），`enabled && defer-login-handler` 时调用 `deferLoginHandlerUntilActive(true)`，将 `h2l_login_handler` 延迟到 `channelActive` 插入，使 Raknetify2 的 `raknetify-velocity-event-listener` 先收到 `EncryptionResponsePacket` 并完成 `ENCRYPTION_ENABLED` 时的 `MultiChannellingEncryption` 安装；诊断处理器只告警/记录顺序；核心延迟安装单测 + 模块单测覆盖。⚠️ 需在真实 Raknetify2 + Velocity 环境复测。
- **Yggdrasil 断线竞态**：`HyperZonePlayerAccessor` 新增 `getByChannelOrNull`；`YggdrasilAuthModule` 的启动/准备/首批失败通知/等待区派发全部改用可空查询；断线取消任务不缓存失败结果；玩家已离线时清理缓存并完成/终止 claim，避免 `未找到对应的 HyperZonePlayer` 协程崩溃。
- **核心**：`onDisable` 停止 claim 执行器并断开数据库；`fireTableSchemaCreateAll()` 在模块注册后触发 `TableSchemaEvent.CREATE_ALL`；`VServerAuthStartEvent` 在 `LoginManager.dispatch` 前触发；`LoginHandleResult.userUUIDHint` 在 `overVerifyInternal` 消费（校验存在/一致）；slow-test 下外部 `overVerify` 返回 `BLOCKED_BY_SLOW_TEST`，`/over` 走 `overVerifyBySlowTestCommand`；`BindingCodeConfig.expireMinutes` 过期逻辑；`/hzl reload` 刷新全部注册配置；`NettyLoginSessionHandler` 无效 playerKey 补 `return`；`LoginManager` 断线清理 ready/conflict 状态；`createUserWithInitialIdentity` 回滚 IGP + User；`/hzl uuid`/`user use` 占位符补齐。

### 11.3 仍存在/未验证项

- **待实机/集成验证**：真实 Velocity/CTD 反射与协议时序（outpre 阻塞/桥接、1.20.2-26.x CONFIG/PLAY、`/rename` 后 yggd/offline/floodgate 实际重试、Floodgate 注入顺序、Raknetify2 客户端 pipeline/加密/压缩/多通道实机联调）、MultiLogin/AuthMe 真实 schema 与 MySQL/SQLite 方言、MineSkin 实际 API、Paper codec 导出、CTD 独立构建、`OutPreBackendBridge` <1.20.2 状态。
- **仍需关注**：`DatabaseManager.dropTables()` 无调用；`CredentialChannelRegistry` 核心仍不校验注册；`getActiveInGameProfile` 读中写；`runClaims` 已移到 `claimExecutor`（默认单线程）但仍在 executor 内同步执行 DB I/O；`profile-skin` 配置未注册热重载（启动快照）；`data-merge` 无 dry-run；`backend-nanolimbo` 真实客户端 1.13～26.4 握手/转发需实机验证；26.4 新登录链路（X25519/ApplyOptions/延迟压缩/LoginSuccess options）已按上游合并并通过单测/编译，真实 26.4 客户端联调待实机验证；`helper-chatsession` 结构启发式误判可能；`auth-offline` 部分行为（邮箱恢复与连接名不一致等）需实机复核。
- **测试现状**：`bash ./gradlew test spotlessCheck` → **BUILD SUCCESSFUL**（372 tests / 0 failed / 0 skipped；velocity 126、api 19、auth-offline 33、auth-floodgate 28、auth-yggd 18、profile-skin 27、helper-chatsession 48、safe 29、data-merge 8、backend-nanolimbo 3、compat-raknet 8、ipjoin-broadcast 25）。本轮删除 backend-hzlimbo 25 例，新增 backend-nanolimbo 内嵌服务器 2 例；随后修复 auth-yggd `EntryConfigManager` 传入抛异常 defaultProvider 导致 ConfigLoader schema 检查误报的问题，并新增 `EntryConfigManagerTest` 1 例；`vc-runtest` 实跑确认内嵌 NanoLimbo 1.16.0 在 127.0.0.1:30066 启动并加载模块。后续修复 `bindcode use` 提示“当前没有可绑定的认证凭证”：`LoginManager.runClaims` 在认证成功但未 attach（`VERIFIED_UNBOUND`）时不再清空已提交凭证，并支持同渠道重新派发替换凭证；新增 `LoginManagerTest` 2 例（未绑定凭证保留、同渠道重派发替换）。随后优化等待区提示：`player.enter-waiting-area` 改为多行说明（临时空间不影响存档/背包、验证后自动进服、冲突处理、可随时退出游戏）；`player.verified-unbound`/`ingame-profile-conflict`/`profile-conflict-*`/`chat.*`/`exit.still-in-waiting-area`/绑定码冲突提示改为分步、少术语、含下一步引导；Yggdrasil/Floodgate/offline 等待区文案同步优化；内嵌 NanoLimbo 默认 `settings.yml` 的标题/副标题/BossBar/动作栏/加入消息/玩家列表改为中文“认证等待区”提示（`playerList.username` 保持 ASCII `WaitingArea`）；新增 `MessageServiceTest` 等待区文案与 MiniMessage 渲染 2 例 + `HyperZoneLimboServerTest` 内置默认配置启动用例。随后移除 Yggdrasil 多入口首批失败玩家提示与失败原因中的英文技术细节，新增 `YggdrasilMessageResourcesTest` 3 例（首批提示 key 已移除、玩家原因无技术占位符、中文原因无英文字母）。随后修复“多入口 Yggdrasil 已通过仍提示验证失败/重复提示/英文提示”：`AuthListener` 自动重派发跳过重复验证（新增 `AuthListenerTest` 1 例）、`MessageService` 未收到 ClientSettings 前不使用 Velocity 默认 `en_us`（新增 `MessageServiceTest` 1 例）、Floodgate 建档冲突提交未绑定凭证并支持改名（新增 `FloodgateAuthServiceTest` 2 例）、`/rename` 无凭证专用提示（新增 `RenameCommandTest` 1 例）。随后将 `ipjoin-broadcast` 内置为独立模块，新增 `ipjoin-broadcast` 23 例（配置/注释/热重载、归属地解析与缓存、HTTP 获取器本地服务、监听广播/去重/失败/无 IP/非法配置），全量 316 例通过。
