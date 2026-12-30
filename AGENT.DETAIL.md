# HyperZoneLogin 项目详细记忆附录（AGENT.DETAIL.md）

> 本文件是 [memory.md](memory.md) 的**详细附录**：逐模块源码考古、流程细节、配置项、潜在 bug 与文档漂移清单，解释“现状是什么、为什么、改哪里”。
> 主记忆 [memory.md](memory.md) 已包含核心结构与开发速查（因 DSH 工作区指令自动加载预算约 64KB）；需要深入某模块时再读本文件。强制工程规范见 [AGENT.MD](AGENT.MD)（冲突时以 AGENT.MD 为准）。
> 基线：`master @ 49d6f79`（2026-12-15）静态阅读；2026-12-16 完成风险修复/TOML 迁移；2026-12-17 删除 `backend-hzlimbo`，改为内嵌 NanoLimbo 1.16.0（`backend-nanolimbo`，支持 1.7～26.4）并跑通全量测试（`./gradlew test spotlessCheck`，288 tests / 0 failed）；外部依赖内部实现仍标“未验证”；2026-12-21 选择性合并上游 `HyperZoneLogin/HyperzoneLogin` 26.4 兼容提交 `6bbe677`（Velocity 4.4.1、X25519/ApplyOptions/延迟压缩/LoginSuccess options、Paper 26.4 codec 工具、`@HZL-COMPAT[26.4]` 与 AGENT.MD §14），跳过 `backend-hzlimbo` 相关改动（本 fork 用内嵌 NanoLimbo 1.16.0，已原生支持 26.4）。`⚠️` = 文档与实现不一致、潜在 bug 或与 AGENT.MD 有张力。
> 维护：改动登录流程/模块/配置/命令/表结构/构建后同步更新本文件与 [memory.md](memory.md) 对应章节；逐模块详细考古草稿在 `.agentcache/memory/*.md`（本地缓存，gitignored）。

## 0. 速览

- **HyperZoneLogin (HZL)**：基于 **Velocity 4.4.1**（CTD 4.4.1-SNAPSHOT）的 Minecraft 代理层统一认证/登录框架（Java 25 + Kotlin 2.4.0 + Gradle 9.8.0）。未认证/未 attach 玩家被限制在等待区，认证并 attach 正式 User 后才放行到游戏区。
- **三层身份分离**：`HyperZoneCredential`（渠道认证/绑定）→ `User`（HZL 账号）→ `InGameProfile`（游戏内 name/uuid，一账号多条）。游戏内身份默认用 `remap.prefix` 生成 HZL UUID（`remap.useHzlUuidAsDefaultIdentity=true`），不直接取渠道 UUID。
- **等待区两模式**（`core.toml` `vServer.mode`）：`outpre`（默认/推荐；Netty 层接管登录，直连认证服或内置 NanoLimbo（`backend-nanolimbo`，1.7～26.4）；在线玩家可走 struck 阻塞认证）与 `backend`（重定向到 Velocity 已注册的真实等待服）。
- **认证模块**：`auth-offline`（本地账号/邮箱恢复/TOTP/session）、`auth-yggd`（Yggdrasil `hasJoined` 多 Entry 并发验证）、`auth-floodgate`（Bedrock/Floodgate 可信渠道）。
- **功能模块**：`safe`（入口限流/冷却/strict/用户名校验）、`data-merge`（MultiLogin/AuthMe 迁移）、`profile-skin`（皮肤提取/MineSkin 修复/缓存/注入/self replay）、`helper-chatsession`（拦截 `CHAT_SESSION_UPDATE`）、`backend-nanolimbo`（内嵌 NanoLimbo 等待区，1.7～26.4，仅 outpre）。
- **工具链**：`cli`（easydeploy，打进 monolith）、`paper`（`hzl-codecgen` 导出 registry codec/tags）、`vc-runtest`（本地 Velocity 测试桥接）、`buildSrc`（运行库清单 Gradle 插件）。
- **关键入口**：`HyperZoneLoginBootstrap.java` → `HyperZoneLoginMain.onEnable`；`LoginManager`；`VelocityHyperZonePlayer`；`VelocityNetworkModule`；`OutPreVServerAuth` / `BackendAuthHoldListener`。
- **先读**：`AGENT.MD` → §4 → §5 → 对应模块 → §12 → §13。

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
| auth-floodgate | `subplugin/auth-floodgate/` | `hzl-auth-floodgate`；`AuthFloodgateBootstrap`/`FloodgateSubModule` | Floodgate/Bedrock 渠道（需 floodgate）；基岩皮肤 SkinApplyEvent/属性接入、网易基岩登录方式标记 |
| safe | `subplugin/safe/` | `hzl-safe`；`SafeBootstrap`/`SafeSubModule` | 入口限流/冷却/strict/用户名校验 |
| data-merge | `subplugin/data-merge/` | `hzl-data-merge`；`DataMergeBootstrap`/`MergeSubModule` | MultiLogin/AuthMe 迁移 |
| profile-skin | `subplugin/profile-skin/` | `hzl-profile-skin`；`ProfileSkinBootstrap`/`ProfileSkinSubModule` | 皮肤提取/修复/缓存/注入/replay；Floodgate 受信任上游纹理与晚到广播 |
| helper-chatsession | `subplugin/helper-chatsession/` | `hzl-helper-chatsession`；`HelperChatSessionBootstrap`/`HelperChatSessionSubModule` | 拦截后端 `CHAT_SESSION_UPDATE` |
| ipjoin-broadcast | `subplugin/ipjoin-broadcast/` | `hzl-ipjoin-broadcast`；`IpJoinBroadcastBootstrap`/`IpJoinBroadcastSubModule` | 进服 IP 归属地 + 登录方式广播（`GameAreaEnterEvent` 触发；查询 uapis.cn 并广播给游戏区玩家） |
| backend-nanolimbo | `subplugin/backend-nanolimbo/` | `hzl-backend-nanolimbo`；`NanoLimboPlugin`/`NanoLimboSubModule` | 内嵌 NanoLimbo 等待区（1.7～26.4，仅 outpre；vendored NanoLimbo 1.16.0 源码） |
| compat-raknet | `subplugin/compat-raknet/` | `hzl-compat-raknet`；`CompatRaknetBootstrap`/`CompatRaknetSubModule` | Raknetify2 客户端 pipeline 兼容（需 `raknetify`） |
| buildSrc | `buildSrc/` | Gradle 插件 `icu.h2l.runtime-dependencies` | `needPackageCompileOnly` + 生成运行库清单 |

**依赖**：`api` ← `velocity`（`implementation`，主 jar 打入 api classes）；subplugin `compileOnly(:api)` + velocity-api（运行时由主插件提供 api 类）。`velocity` 还 `implementation(:cli)`（源码未 import，主要供 monolith）。`data-merge` 额外 compileOnly 三个 auth 模块。`monolithJar` 合并 11 个内置模块 + cli classes（排除各模块 `velocity-plugin.json` 与运行库清单），由 `EmbeddedModuleRegistry` 反射实例化。`velocity` 兼容层按 `-PvelocityCtd=true` 在 `src/official/kotlin` / `src/ctd/kotlin` 切换。源码约 4.2 万行：velocity 1.68 万/114 文件、api 5.7k/70、auth-offline 5.4k/47、auth-yggd 3.7k/41、profile-skin 2.6k/29、helper-chatsession 2.3k/23、auth-floodgate 2.3k/29、data-merge 1.7k/23、cli 1.9k/13、safe 1.1k/21；另含 vendored NanoLimbo 1.16.0 源码。

## 2. 构建、测试、运行与发布

- **工具链**：Gradle **9.8.0**（wrapper 腾讯镜像）、JDK **25** toolchain（foojay）、Kotlin **2.4.0**、Velocity/CTD **4.4.1 / 4.4.1-SNAPSHOT**、Configurate 4.2.0（配置模型/HOCON 迁移兼容）、tomlj 2.2.0（TOML 解析/输出）、Adventure 4.19.0、Exposed 0.58.0、HikariCP 5.0.1、Netty **4.2.22.Final**、Floodgate 2.2.5-SNAPSHOT（根构建额外配置 `repo.opencollab.dev/maven-releases` 以解析 cumulus 等传递依赖）、Paper API `26.4.build.+` + paperweight `2.0.0-beta.24`。
- **版本号**（`build.gradle.kts:34-187`，配置期）：`baseVersion + suffix + "-" + git8`；`WEEKLY`=`YY.Www.patch`（ISO 周），其余=`YY.M.patch`；当前预期 `26.12.2-SNAPSHOT-49d6f79`。git id：`-PversionGitOverride` → 环境变量 `HZL_GIT_ID/GITHUB_SHA/...` → `.git/HEAD`。`gradle.properties`：`versionPatch=2`、`releaseChannel=SNAPSHOT`、`apiVersion=1.0.0`、`apiReleaseChannel=SNAPSHOT`；`printVersionInfo` 打印分量。API 版本独立。
- **Spotless**：只配 `licenseHeader`（AGPL-3.0-or-later，`HEADER.txt`），无 ktlint/ktfmt；只覆盖 `.kt` 与列出的 Gradle KTS，不含 Java 源与 buildSrc；`check` 依赖 `spotlessCheck`。本工作区 `gradlew` 无执行位（用 `bash ./gradlew` 或 `chmod +x`）；Gradle wrapper 需写 `~/.gradle`（沙箱只读会失败）。
- **产物/命令**：
  - `./gradlew build`：全量（所有子项目 build + 测试 + spotlessCheck + monolith + split + paper + vc-runtest）。
  - `:velocity:jar` → `velocity/build/libs/HyperZoneLogin-<ver>.jar`（split 主插件，含 api classes、`velocity-plugin.json`、运行库清单）。
  - `:velocity:monolithJar` → `...-all.jar`（主插件 + 10 内置模块 + cli；`Main-Class: icu.h2l.login.cli.Main`）；`buildMonolith`/`collectPluginJars` → `build/HZL/`。
  - `collectSplitPluginJars` → `build/HZL-split/`（主插件 + 10 个 `HZL-*.jar`）；`buildCtdDistributions` → 独立 `--no-daemon :velocity:jar :velocity:monolithJar -PvelocityCtd=true` → `build/HZL-ctd/`。
  - `:api:publishToMavenLocal` → `icu.h2l.login:api:1.0.0-SNAPSHOT` + sources；`:paper:build` → `paper/build/libs/paper-<ver>.jar`；`:vc-runtest:runVelocity`；`spotlessApply`/`spotlessCheck`；`printVersionInfo`。
- **运行时依赖**：第三方库**不打进 jar**。`buildSrc` 的 `needPackageCompileOnly` = `compileOnly` + `needPackage`；`generateRuntimeDependencyMetadata` 生成 `META-INF/hzl/runtime-dependencies.properties`（`count` + 每组 `group/name/version/sha256(Base64)`，含传递依赖）。启动时 `HyperZoneLoginBootstrap` 构造器先 `loadRuntimeLibraries()`：`HyperDependencyManager` 按阿里云→腾讯→Maven Central 下载校验到 `<dataDir>/libs`，经 `RelocatingDependencyPathProcessor`（bStats 重定位 `icu.h2l.login.libs.bstats`）后反射 `addPath` 注入 classloader；失败抛错。`auth-offline`/`data-merge` 独立插件也各自加载清单（`cli` 用 `META-INF/hzl/cli-runtime-dependencies.properties`）。`velocity` 的 bStats 编译期桩由 `relocateBstatsCompileOnlyJar` 生成到 `velocity/.gradle/hzl/compile-only/`。CTD 必须独立 `--no-daemon` 子进程构建（避免 Kotlin 增量编译器 `FilePageCache` 冲突）。`ProcessResources` 用 `doLast` 替换 `velocity-plugin.json` 的 `${pluginVersion}`（规避 IDEA `MatchingCopyAction` 警告）。
- **CLI**：`Main`→`DependencyBootstrap`→`CliEntrypoint`→`HzlCli`→`easydeploy`；`java -jar build/HZL/HyperZoneLogin-<ver>-all.jar easydeploy`。参数：`--velocity-port`(25577)、`--game-port`(30067)、`--bind`(0.0.0.0)、`--forwarding-secret`、`--plugin-jar`（缺省自动复制当前 monolith jar）、`--overwrite`、`--paper-version`(latest)、`--paper-config auto|modern|legacy`、`--no-paper-download`、`--list-paper-versions`、`--velocity-version`(latest)、`--no-velocity-download`、`--list-velocity-versions`。生成 `velocity/{velocity.toml,forwarding.secret,start.bat|sh,plugins/...}`、`play/{server.properties,config/paper-global.yml|paper.yml,spigot.yml,start.bat|sh}`、根 `start-all.bat`/`stop-all.bat`；不生成 `eula.txt`/`start.toml`（需手建 `velocity/plugins/hyperzonelogin/start.toml` 且 `ready=true`）。下载源 PaperMC v3 API；失败只告警、退出码仍 0。默认等待区依赖插件默认 `core.toml`（outpre + 内嵌 `backendNanolimbo` + `authHost:authPort=127.0.0.1:30066`），不部署独立 lobby。
- **paper**：`CodecDumpPlugin`（`hzl-codecgen`）启动即导出 + `/codecgen`（`hzl.codecgen`）→ `plugins/hzl-codecgen/codec_<key>.snbt`、`tags_<key>.snbt`（协议号映射 `>=777→26_3 ... >=766→1_20_5, else 1_20`），并打印 8 个关键 clientbound 包 id。当前内置 HzLimbo 已删除，本工具保留用于 limbo 协议研究/未来扩展；内嵌 NanoLimbo 的协议资源在 `subplugin/backend-nanolimbo/NanoLimbo/src/main/resources/dimension/`（NBT 格式）。
- **vc-runtest**：`./gradlew :vc-runtest:runVelocity`；`run/` 生成 `velocity.toml`（25575；play 30067；outpre-auth 30066；online-mode=false）、`forwarding.secret`、bStats 禁用、`plugins/hyperzonelogin/start.toml`（ready=true）。`VcRuntestPlugin` 实现 `HyperZoneApi`，用 child-first 类加载器从 `java.class.path` 侧载 `HyperZoneLoginMain` 与各模块（不复制 split 包、不做运行库下载/bStats）；runtimeClasspath 含 `backend-nanolimbo`，启动时在 30066 拉起内嵌 NanoLimbo（已实跑验证）。⚠️ README 已过时（`VcRuntestBootstrap`/`collectSplitPluginJars`/`bundleDir` 均不存在）。
- **CI**：`weekly-release.yml` 周日 18:00 UTC + 手动：`clean build buildAllDistributions -PreleaseChannel=WEEKLY`，可选 CTD（`continue-on-error`），发布 `weekly-YYYY.Www` prerelease（tag 4 位年，Gradle 版本 2 位年）；`gemini-review.yml` 用 Gemini 审 PR diff（截断 30k 字符）。
- ⚠️ 文档漂移：`cli/README.md`（根 `paper-*.jar`、输出 jar 名、`./gradlew cli:build` 可直接运行）；`velocity/README.md`（`ProfileTable`/`registerModule` 单参/`TableSchemaEvent` 统一建表等旧描述）；Issue/PR 模板仍用 `openvc` 与旧 jar 名。

## 3. 核心启动与模块加载（`HyperZoneLoginMain.onEnable`）

1. `HyperZoneLoginBootstrap` 构造：`loadRuntimeLibraries()` → `new HyperZoneLoginMain(...)` → `HyperZoneApiProvider.bind(this)`；`onEnable` 调 `runtime.onEnable` 后初始化 bStats（id 30691）。⚠️ `onDisable` 只关 bStats，`DatabaseManager.disconnect()` 生产无调用。
2. `registerApiLogger()`；`StartConfigLoader.load(dataDir)` 读 `start.toml`（`language`、`ready`）；`ready != true` 直接 return。
3. 用 `start.toml.language` 绑 `ConfigCommentI18nService`；`loadCoreConfig()` 读 `core.toml` → `CoreConfig`；用 `messages.defaultLocale` 重绑注释翻译；`HZLConfigRegistry.register("core", coreConfigAccess)`。
4. `CredentialChannelRegistryImpl`；`MessageService.load(coreConfig.messages)`（复制内置 `messages/{en_us,zh_cn}.toml`，扫描 `messages/**` 合并）；绑 `HyperZoneMessageServiceProvider`。
5. `connectDatabase()`：SQLITE（Hikari 单连接 + WAL）/MYSQL/MARIADB/POSTGRESQL；H2 直接抛错；未知类型回退 SQLite。`DatabaseManager.connect()`。
6. `LegacySchemaMigrator.migrateStructure()` → `createBaseTables()`（`hzl_user` 再 `in_game_profile`+`binding_code`）→ 构造 helper → `migrateLegacyUserData()` → `dropLegacyUserColumns()` → `BindingCodeDatabaseHelper`。
7. 构造 `VelocityHyperZoneUserService`（绑 `HyperZoneUserServiceProvider`）→ `InGameProfileSyncService` → `LoginManager`（绑 `HyperZoneCredentialFlowProvider`）→ `BackendRuntimeProfileCompensator` → `UserBindingCodeService`（绑 `CredentialChannelRegistryProvider`）。
8. 选等待区适配器：`normalizeVServerMode`：空/`auto`/`limbo` → 警告回退 `backend`；`outpre` 且地址有效 → `OutPreVServerAuth.init()`（注册虚拟 server `authLabel`，默认 `outpre-auth`）；`backend` 且 `fallbackAuthServer` 非空 → `BackendAuthHoldListener`；否则报错。
9. `HyperChatCommandManagerImpl.bindVServer(proxy, adapter)`；注册 adapter 事件与 `UnAttachedPlayerListener`；注册 `exit`、`rename`、`bindcode`(别名 `bcode`)、`unbind`(别名 `unlink`)；`debug.slowTest.enabled` 时注册 `over`。
10. `VelocityNetworkModule.install(plugin)`（核心硬依赖，不走子模块）。
11. `registerConfiguredEmbeddedModules()`：`backendNanolimbo`（仅 outpre）、`authFloodgate`、`authOffline`、`authYggd`、`safe`、`profileSkin`、`dataMerge`、`helperChatSession`、`compatRaknet`。规则：`core.toml` 的 `modules.*` 开关 false → 跳过；同名外部插件已加载 → 跳过内置；`requiredPluginIds` 缺失（floodgate / compat-raknet 需 `raknetify`）→ 跳过；反射类不存在（split 包）→ 跳过；`registerModule` 捕获异常只记日志。
12. 注册 `/hzl` Brigadier 命令；`needsBackendInitialProfileCompat()`（backend）时注册 `BackendProfileLayerCompatListener`、`BackendLoginProfileReplaceListener`。
13. 注册监听器：`AttachedUserInitialGameProfileListener`、`LoginProfileReplaceDefaultListener`、`backendRuntimeProfileCompensator`、`LoginVerifyListener`、`PlayerAreaLifecycleListener`、`HyperZonePlayerManager`；SNAPSHOT 打印内测警告。

**模块加载**：内置 spec 在 `velocity/.../module/EmbeddedModuleRegistry.kt`（`configKey/displayName/externalPluginId/implementationClassName/requiredPluginIds`），反射无参构造 `HyperSubModule`。外部插件在 `onEnable` 检查 `hyperzonelogin` 后 `HyperZoneApiProvider.get().registerModule(XxxSubModule())`（→ `HyperZoneLoginMain.registerModule`）。⚠️ 外部插件“will wait until available”只打印 warning、无重试；split 插件不检查 `modules.*`/`vServer.mode`（可绕过核心禁用）。
**重载**：`/hzl reload` → 重读 `core.toml`（含注释 i18n/`HZLConfigRegistry`）、重载消息、同步 slow-test 命令；**不**重载 DB 连接、adapter 选择、命令/监听器，也**不**重载各模块配置（多数模块配置未注册 `HZLConfigRegistry`，需重启）。

## 4. 登录全链路

### 4.1 阶段 0：Netty 登录拦截与 PreLogin

`VelocityNetworkModule.install` 反射包裹 `ConnectionManager.serverChannelInitializer`（客户端）与 `backendChannelInitializer`（后端），并在 `ListenerBoundEvent` 补注入既有端口。

- 客户端 pipeline：`NettyLoginSessionHandler`（挂在 Velocity `"handler"` 前）接管 `ServerLoginPacket`/`EncryptionResponsePacket`；启用 `compat-raknet` 时该 handler 延迟到 `channelActive` 才插入（位于 Raknetify2 监听器之后）：
  1. 校验 `IdentifiedKey`（1.19–1.19.2 强制；⚠️ 无效/缺失分支 `disconnect` 后缺 `return`）→ fire 原生 `PreLoginEvent`（`forceOfflineMode` 等）。
  2. 反射 `inbound.fireLogin` 后 fire `OpenPreLoginEvent(uuid, userName, host, playerIp, channel)`（`@AwaitingEvent`）：可改 `isOnline`（默认 true）、`allow`、`disconnectMessage`；`resolvedOnlineMode = event.isOnline && !preLogin.isForceOfflineMode`。
  3. 加密握手（1.20.5+ 离线也发加密包；低版本仅在线模式发）；解密后 `doLogin`。
  4. `doLogin`：`actualUuid = holderUuid ?: RemapUtils.genUUID(username, remap.prefix)`；fire `OpenStartAuthEvent(userName, userUUID, serverId, playerIp, channel, isOnline)`，预置 `gameProfile = GameProfile(actualUuid, username, [])`；可改 `gameProfile/allow/disconnectMessage`。
  5. `createHandler`：`serverAdapter is OutPreVServerAuth` → `OutPreAuthSessionHandler`；否则 Velocity 原生 `AuthSessionHandler`（backend）。`mcConnection.setActiveSessionHandler(LOGIN, handler)` 并移除自身。
- `HyperZonePlayerManager` 监听 `OpenPreLoginEvent`（priority `Short.MIN_VALUE`，最后执行）创建 `VelocityHyperZonePlayer`：`loginIdentity = ClientLoginIdentity(loginName, loginUuid ?: genUUID(name, prefix))`，`isOnlinePlayer = resolvedOnlineMode`；按 channel 映射；`DisconnectEvent` 触发 `PlayerAreaLifecycleListener.onDisconnect` 并清凭证/缓存。
- 客户端 pipeline 末尾挂 `ServerLoginSuccessPacketReplacer`；后端 pipeline 挂 `LoginProfilePacketReplacer`（`sl_r_rpl`），backend 另有 `BackendWaitingAreaPlayerInfoFilter`（可配）。

### 4.2 阶段 1：初始 GameProfile 校验

`GameProfileRequestEvent` → `LoginVerifyListener` fire `VerifyInitialGameProfileEvent(connection, gameProfile)` 并 `join`：`AttachedUserInitialGameProfileListener`（已 attach 且与活动 IGP 语义一致→`pass=true`）；`BackendProfileLayerCompatListener`（backend 临时档案 `HZL`+`check` UUID→pass）；`FloodgateGameProfileListener`（识别 Floodgate→`acceptInitialProfile`→pass）。仍 `pass=false` → 以 `PLUGIN_CONFLICT_MESSAGE`（硬编码“登录失败：检测到插件冲突。”）断开。

### 4.3 阶段 2：进入等待区 / 认证触发

**A. outpre（`OutPreVServerAuth` + `OutPreAuthSessionHandler`）**

`activated()` → `prepareLoginConnection` → `outPre.beginInitialJoin(player, handler)`：`injectProxyPlayer(player)`（仅一次）、创建 `OutPreInitialJoinSession`、登记 `states[channel]`/`initialJoinSessions[channel]`、`suspendMessageDelivery()`、`session.onLoginActivated(this)`。模式：`shouldUseBlockingMode = vServer.outpre.struckOnlineMode && hyperPlayer.isOnlinePlayer`。

- **阻塞认证（struck，在线玩家）** `BlockingInitialJoinSession`：客户端停在 LOGIN 阶段，先 `publishAuthStartEvent` → `LoginManager.dispatch`；成功且 attach → `OutPreVServerAuth.onVerified` → `session.onVerified` → `handler.finalizeVerifiedLogin`（未发 success 时先把 `loginSuccessIdentity` 设为活动 IGP；fire `GameProfileRequestEvent` → `ProfilePropertiesApplySupport.applyAsync` → 写 profile → `PermissionsSetupEvent` → `LoginEvent` → 注册连接）→ `sendLoginSuccess()`（经 `ServerLoginSuccessPacketReplacer` 记录最终身份）→ 客户端 `LoginAcknowledged` → `enterPostLoginPhase`（CONFIG/PLAY、`PostLoginEvent`）→ `onClientLoginCompleted` → `finishRegisteredLogin` → `runWhenFloodgateSkinReady`（Floodgate 且代理 UUID 与登录身份一致时，最多等 2s 让 `textures` 到达，避免转发缺皮肤）→ `release` → 连目标服（`resolveReleaseTarget`：记住的 returnTarget 或 Velocity 初始目标）。失败/超时/无 claim → `fallbackToWaitingArea`：改为 `BridgeWaitingAreaJoinSession`（复用 `OutPreState`，`shouldPublishAuthStartAfterJoin=true`），补发 success（未 attach → `loginSuccessIdentity` 回退 `loginIdentity`），进入等待区并在桥接上认证服后再次 dispatch（`source=onAuthServerJoined`；`auth-yggd`/`auth-floodgate` 对本次会话已派发过的 channel 跳过重复验证，避免重复提示和“先通过、后失败”；`/rename`、`/hzl re` 的显式重派发仍会重试；仍失败则需手动 `/login` `/register`）。
- **等待区桥接（离线玩家或关闭 struck）** `BridgeWaitingAreaJoinSession`：`onLoginActivated` 先解析登录成功身份（已 attach → 活动 IGP；否则 fire `ResolveLoginSuccessIdentityEvent`，离线已绑定账号由 auth-offline 预解析为活动 IGP；未解析回退 `loginIdentity`）再 `sendLoginSuccess()`（身份=`loginSuccessIdentity`）→ `LoginAcknowledged`/PostLogin → `onClientLoginCompleted` 建 `OutPreBackendBridge`（自建 `VelocityServerConnection` + 真实 Netty 连到 `authHost:authPort`，可伪造 `presentedHost/Port/PlayerIp`；`presentedPlayerIp` 当前未使用 ⚠️）→ 切换 `OutPreClientBridgeSessionHandler` → 连上认证服 `onJoined` → `onAuthServerJoined`：`hasConnectedToAuthServerOnce=true`、`resumeMessageDelivery()`、`publishAuthStartEvent(source=onAuthServerJoined)`（dispatch 认证）、fire `VServerJoinEvent`（区域事件/离线提示）。认证成功 attach → `onVerified` → `finishVerifiedFlow`：若已发 success 且 `loginSuccessIdentity` 与 attach 后活动 IGP 不一致（等待区 `/bindcode use` 绑定到不同 UUID 档案），`reconnectForIdentityMismatch` 提示 `player.identity-changed-reconnect` 并断开重连（15s 防循环；在线需 struck、离线依赖下次预解析）→ 否则 `finalizeVerifiedLogin`（已发 success 故不改 `loginSuccessIdentity`）→ `finishRegisteredLogin` → `runWhenFloodgateSkinReady`（同上）→ `releaseToVelocity` → 连目标服。
- `OutPreState`：`inAuthHold`、`hasConnectedToAuthServerOnce`、`verifiedExitPending`、`initialFlowPending`、`returnTargetServerName`、`authTargetLabel`；`needsAuthServerProtection = inAuthHold || !hasConnectedToAuthServerOnce || initialFlowPending`，期间 `ServerPreConnectEvent` 拦截切服（记住目标，若 `rememberRequestedServerDuringAuth=true`）。`/exit`：`exitWaitingArea`（`initialFlowPending` 时直接断开；否则标记 `EXIT_REQUEST` 回目标服）。`/hzl re` → `reJoin`（⚠️ 仅 dispatch，不重建 state/不桥接；已 attach 玩家直接返回；实际基本不可用）。

**B. backend（`BackendAuthHoldListener`）**

- `PlayerChooseInitialServerEvent`：`injectProxyPlayer(player)`，已 attach 放行；否则记录 `BackendHoldState`（记住 initialServer 为 returnTarget）、`startAuthHold`（直接 `LoginManager.dispatch`，metadata `source=backend-auth-hold`）、`suspendMessageDelivery()`、`event.setInitialServer(fallbackAuthServer)`。
- `ServerPreConnectEvent`：hold 保护期内只允许去 `fallbackAuthServer`；其他目标记住并提示 `MUST_VERIFY_BEFORE_TRANSFER`（首次重定向等待服，之后 deny）。`ServerPostConnectEvent`：当前服==authServer → `onAuthServerJoined`（`hasConnectedToAuthServerOnce=true`、fire `VServerJoinEvent`；若 `verifiedExitPending` 则放行）。`onVerified`：`inAuthHold=false`；未连过等待服 → `verifiedExitPending=true`；否则 `connectVerifiedPlayerToTarget`（记住目标服或 Velocity 初始目标）。
- compat（仅 backend）：`BackendProfileLayerCompatListener`（OpenStartAuth 换临时档案 + VerifyInitial 放行 `HZL`/`check` 档案）、`BackendLoginProfileReplaceListener`（`PostOrder.LATE` 对等待服强制临时档案）、`BackendRuntimeProfileCompensator`（监听 `UserAttachedEvent`，按 `name-hot-change`/`uuid-hot-change` 热改在线 `ConnectedPlayer` 并重写 Velocity 索引；`isRegisteredInProxy` 已修正为 UUID/名称任一命中）、`BackendWaitingAreaPlayerInfoFilter`（Netty 过滤等待区 `UpsertPlayerInfoPacket`，受 `player-info-compensation` 控制）。

**放行闸门**：`UnAttachedPlayerListener`（`ServerPreConnectEvent`，priority `Short.MIN_VALUE`）——未 attach 玩家只能去等待区（或 adapter 内部持有），否则 deny/重定向；找不到 `HyperZonePlayer` 或异常 → deny+踢出（`MISCONFIGURED_DISCONNECT`）。

### 4.4 阶段 3：认证模块 claim 与并发 dispatch（`LoginManager`）

- 触发：outpre 的 `publishAuthStartEvent`（beginInitialJoin/onAuthServerJoined/reJoin）与 backend 的 `startAuthHold` 直接调 `LoginManager.dispatch(proxyPlayer, hyperZonePlayer, metadata)`；`dispatch` 开头 fire `VServerAuthStartEvent`（监听器异常仅记日志）。
- `dispatch`：已 attach → `ALREADY_VERIFIED`；fire `LoginHandleRequestEvent`（各模块 `event.claim(moduleId) { ctx -> CompletableFuture<LoginHandleResult> }`）；无 claim → `NO_CLAIMS`；`runClaims` 并行执行全部 claim，**默认 12s 超时**（`DEFAULT_TIMEOUT_MILLIS=12_000`），首个成功短路并 cancel 其余。
- claim 结果：`success=true` 且已 attach → `SUCCESS`；`success=true` 带 `credential` → `submitCredentialByChannel`（同 channel 已有凭证抛错，需先 `replaceCredential`）→ `bindSubmittedCredential` → `overVerify`：已 attach → `onUserAttached`；否则 `resolveAuthenticatedUser(player)`（取已提交凭证 `getBoundUserUUID()` distinct：空→null；多个冲突→抛错；1 个→查 User，不存在抛错）→ `attachUser(player, user.id)`（先 `attachInGameProfileIfNeeded` 再 `userService.attachUser` 写缓存 + fire `UserAttachedEvent`）。`InGameProfileConflictException` → 发 `INGAME_PROFILE_CONFLICT` 并重抛（**保留凭证**）；其他异常 → 清 `credentialsByChannel` 并记失败；正常返回但未 attach（认证成功、凭证未绑定任何 User，已发 `VERIFIED_UNBOUND`）→ **保留已提交凭证**并记失败（等待区重新派发时 `submitClaimedCredential` 会用同渠道最新凭证替换，保证 `/rename`、`/bindcode use` 可用；跨渠道仍拒绝覆盖）。`success=false` 记失败，全部失败 → `ALL_FAILED`。
- 结果：`SUCCESS/ALREADY_VERIFIED/NO_CLAIMS/ALL_FAILED/TIMEOUT/INTERNAL_ERROR`。`LoginHandleResult.userUUIDHint` 在 `overVerifyInternal` 消费（凭证未解析出 User 时校验 `canResolveUser` 后按 hint 解析；与凭证解析结果不一致抛错）。`overVerify` 在 `debug.slow-test.enabled` 时被屏蔽（`BLOCKED_BY_SLOW_TEST`），仅 `/over` 走 `overVerifyBySlowTestCommand` 绕过。
- `LoginManager` 还维护 `credentialsByChannel`、`readyTransitionOwners`、`notifiedReadyPlayers`、`lastReadyConflictPlayerIds`（⚠️ 后两者断线不清；`onUserAttached` 吞异常后 `notifiedReadyPlayers` 已加入，重试不再触发）。

### 4.5 阶段 4：attach 与 InGameProfile 编排

- `attachInGameProfileIfNeeded(player, userUUID)`：取当前 channel 凭证；`name = credential.getRegistrationName()?.trim()`（空则跳过）；`uuid = credential.getSuggestedGameUuid() ?: userService.defaultGameUuid(name)`；`findInGameProfileByUuid(uuid)`：已存在且属于当前 User 时，若 name 与渠道最新名不同则调用 `updateInGameProfileName(existing.id, name)`（name/name_lower 同步，uuid 不变；名称冲突抛 `InGameProfileConflictException`），属于其他 User 仅告警跳过；不存在才 `createInGameProfile(userUUID, InGameProfileCandidate(channel=credential.channelId, name, uuid))`。
- `userService.attachUser(player, userUUID)`：查 User → `getActiveInGameProfile(user.id)` → `bindAttachedUser(user, activeIdentity)` → fire `UserAttachedEvent`（不 join）→ 返回 User。`attachUser` 只 attach User + 事件，不写 IGP（读取 IGP 仅用于缓存）。
- `onUserAttached` → `tryLeaveWaiting`：要求 `hasAttachedUser()` 且 `getProxyPlayerOrNull()!=null`；`readyTransitionOwners` 保证同 User 仅一个会话迁移；扫描在线同 User 其他会话（含绑定账号；`kick-existing-players` 开启时不再忽略等待区未通知会话，关闭时仍在等待区且未通知过则忽略）。`DuplicateLoginPolicy` 读取官方 `isOnlineModeKickExistingPlayers`/`isOnlineMode` 或 CTD `isKickExistingPlayers`/`isKickExistingPlayersCheckIp`：允许顶号时对冲突会话发送 `PROFILE_CONFLICT_KICKED` 并 `proxyPlayer.disconnect`（check-ip=true 时要求新会话 IP 与全部旧会话一致，否则拒绝新会话）；不允许顶号时发送 `PROFILE_CONFLICT_SELF/OTHER` 并中止。`notifiedReadyPlayers.add` 去重；`markWaitingAreaLeavePending(VERIFIED)`；`serverAdapter.onVerified(player)`。
- `createUser(credential)`：要求凭证提供 `getRegistrationName()`；`remap.useHzlUuidAsDefaultIdentity=true`（默认）→ 初始 IGP UUID 恒为 `defaultGameUuid(name)`；false → `getSuggestedGameUuid() ?: defaultGameUuid(name)`。`createTrustedUser` 最多重试 3 次，失败回滚 user 行（⚠️ IGP 插入成功但 setActive 失败时只删 user，可能留孤儿 IGP）。`defaultGameUuid(name) = UUID.nameUUIDFromBytes("${remap.prefix}:$name")`（**大小写敏感**，默认前缀 `HyperZone`）。
- `validateInGameProfileCandidate(userUUID?, candidate)`：空名→拒绝；UUID 已被任何 User 占用→拒绝（全局唯一）；`name_lower` 属于其他 User→拒绝（同 User 可同名不同 UUID）。`createInGameProfile` 冲突抛 `InGameProfileConflictException`，若 User 无 active 则设为新记录。`switchActiveInGameProfile` 只切指针（`/hzl user use` 负责更新玩家缓存）。

### 4.6 阶段 5：登录成功包、档案替换与属性注入

- **`ServerLoginSuccessPacketReplacer`**（客户端 channel outbound）：拦截 `ServerLoginSuccessPacket` → fire `ServerLoginSuccessEvent`（可改 `uuid/username/properties` 并置 `rewritePacket=true`）→ **无条件** `markLoginSuccessIdentity(ClientLoginIdentity(msg.username, msg.uuid))`（事件改写后的最终值）→ `markLoginSuccessSent()` → 自移除 → 写出。outpre 的 `mcConnection.write(success)` 与 backend 的 Velocity 原生写包都经过该 pipeline handler，因此两条路径都触发事件并记录身份（阻塞流程=IGP；桥接/回落流程=loginIdentity）。
- **`LoginProfilePacketReplacer`**（后端 channel outbound，`sl_r_rpl`）：首次写 `ServerLoginPacket` 时初始化：取 `ServerConnection` 目标 server；limbo 登录服（`LimboVServer.isLimboLoginServer`）直接 retire；`initialProfile`：未 attach → `getTemporaryGameProfile()`（会话创建时生成的 `HZL<6位随机>` + `check` UUID），已 attach → `getApplyGameProfile()`（触发 `ProfilePropertiesApplyEvent`）；fire `LoginProfileReplaceEvent`（`join`）：
  - `LoginProfileReplaceDefaultListener`（NORMAL）：与当前 Velocity `GameProfile` 语义比较，不同则 `profile=initialProfile; modified=true`；`BackendLoginProfileReplaceListener`（LATE，backend 且目标==fallbackAuthServer）强制临时档案；`FloodgateLoginProfileReplaceListener`（LAST，`authChannelId=="floodgate"`）等待区→临时档案、已 attach→`getApplyGameProfile()`。
  - `modified=true`：重写 `ServerLoginPacket`（`(name, uuid)` 构造，兼容 holderUuid）与 modern forwarding 的 `LoginPluginResponsePacket`（`PlayerDataForwarding.createForwardingData`，从原 content 跳过 32 字节签名读 VarInt 版本）；收到 `LoginPluginResponsePacket` 后 retire；`modified=false` 立即 retire。⚠️ 异常时不写包、不完成 promise。
- **`ProfilePropertiesApplySupport`**：`apply/applyAsync` 触发 `ProfilePropertiesApplyEvent(hyperPlayer, baseProfile, properties)`；监听器可增删改 `properties`；核心组装 `GameProfile(base.id, base.name, event.properties)`；异常时记错误并返回 baseProfile（降级）。
- **区域事件**：`PlayerAreaLifecycleListener`（按 channel 维护 `WAITING/GAME`）：`VServerJoinEvent` → 记录 WAITING（若之前 GAME 先 `GameAreaLeaveEvent(AUTH_REQUIRED)`）→ `WaitingAreaEnterEvent(AUTH_REQUIRED)` + `player.enter-waiting-area`。`ServerPostConnectEvent`：`logicalWaiting = !hasAttachedUser() || adapter.isPlayerInWaitingArea(player)`；逻辑等待直接返回；从 WAITING 转出 → `WaitingAreaLeaveEvent(pendingReason ?: VERIFIED)` + `GameAreaEnterEvent(VERIFIED)`；直接进游戏区 → `GameAreaEnterEvent(DIRECT_JOIN)`；同时 `resumeMessageDelivery()`。`onDisconnect`：按当前区域发 Leave 事件。这些事件**仅提示性**，API 注释明确不得用于权限/放行/状态机（⚠️ 代码中 `logicalWaiting` 死分支存在）。

### 4.7 阶段 6：重认证 / 登出 / 解绑

- `/hzl re`：`triggerVServerReJoinForPlayer` → `adapter.reJoin`；outpre 下只 dispatch（⚠️ 基本不可用）；backend 下重新 hold 并去等待服。
- `/logout`（auth-offline）：`player.resetVerify()` → `LoginManager.resetVerify` 只清凭证 + 就绪临时状态，**不清 `cachedUser`/`cachedActiveInGameProfile`、不切回等待区**（⚠️ 玩家仍 attach，再 `/login` 报 already-logged-in）。
- `/unbind`（`/unlink`）：`UserUnbindService.unbind` 先确认 `getProxyPlayerOrNull()` 在线（避免删了绑定却无法断开的半完成），再只做 `credential.unbind(user.id)` + 成功后清理 `LoginSuccessIdentityHintRegistry` 并 `proxyPlayer.disconnect`；离线渠道使用 `unbind.disconnected-offline` 文案（提示密码/邮箱/TOTP 随渠道账号移除，需 `/register` 或 `/bindcode use`）；`UnsupportedOperationException` → `unbind.unsupported`；禁止任何建档/重绑/改 IGP 补偿。
- 断线：`HyperZonePlayerManager.onDisconnect` → 区域 leave 事件 → 清 `LoginManager` 凭证、`userService.clear`（清 user/IGP/credential 缓存）、移除 channel 映射。

### 4.8 outpre vs backend 对照

| 维度 | outpre（默认） | backend |
|---|---|---|
| 等待区 | 自建直连桥接 `authHost:authPort`（默认内嵌 NanoLimbo）；不依赖 Velocity 正常注册 | 重定向到 Velocity 已注册的 `fallbackAuthServer` |
| 初始接入 | `NettyLoginSessionHandler` → `OutPreAuthSessionHandler` → `beginInitialJoin` | 原生 `AuthSessionHandler` + `PlayerChooseInitialServerEvent` |
| 认证启动 | blocking：`onLoginActivated` 立即 dispatch；bridge：`onAuthServerJoined` dispatch（fallback 不重复） | `startAuthHold`（选服/`reJoin`）dispatch |
| 放行 | `onVerified` → finalize → release → 连目标服 | `onVerified` → 连目标服（未到等待服则 `verifiedExitPending`） |
| 命令兜底 | `states.containsKey(channel)` | 当前在 authServer 上 |
| 登录服档案 | limbo 时 replacer retire | `BackendLoginProfileReplaceListener` 强制临时档案 |
| attach 后补偿 | 不需要（finalize 前完成） | `BackendRuntimeProfileCompensator`（可配） |
| 内嵌 NanoLimbo | 仅 outpre 启用 | 禁用 |
| `getRegisteredVServer()` | 未覆写 → null | 返回 `fallbackAuthServer` |

### 4.9 核心事件总表

| 事件（`api/event/**`） | 触发位置 | 语义 / 可变字段 | 主要监听者 |
|---|---|---|---|
| `OpenPreLoginEvent` | `NettyLoginSessionHandler`（PreLoginEvent 后） | `@AwaitingEvent`；`uuid/userName/host/playerIp/channel`；`isOnline`、`allow`、`disconnectMessage` | safe（MAX）、auth-offline、`HyperZonePlayerManager`（MIN，创建玩家） |
| `OpenStartAuthEvent` | `NettyLoginSessionHandler.doLogin` | `@AwaitingEvent`；`gameProfile`、`allow`、`disconnectMessage` | floodgate（MAX）、auth-yggd、backend compat |
| `VerifyInitialGameProfileEvent` | `LoginVerifyListener`（`GameProfileRequestEvent`） | `@AwaitingEvent`；`pass` | `AttachedUserInitialGameProfileListener`、floodgate、backend compat |
| `LoginHandleRequestEvent` | `LoginManager.dispatch` | `claim(moduleId, handler) → CompletableFuture<LoginHandleResult>`；并行/12s/首个成功短路 | floodgate（`auth-floodgate:primary`）、offline（`auth-offline:auto-session`）、yggd（`auth-yggd:waiting-area`） |
| `AuthenticationFailureEvent` | auth-offline / auth-yggd 失败时 | 纯通知；`authType`(OFFLINE/YGGDRASIL)、`reason` 枚举、`providerId` 等 | safe（`AuthFailureGuardListener` IP 冷却） |
| `ProfileAuthenticatedEvent` | auth-yggd 成功后、attach 前（`@AwaitingEvent`，join） | `authenticatedProfile/entryId/serverUrl` | profile-skin（转 fire `ProfileSkinPreprocessEvent`） |
| `ResolveLoginSuccessIdentityEvent` | outpre 等待区桥接 `onLoginActivated`（`sendLoginSuccess` 前；`@AwaitingEvent`，join） | `loginIdentity` 只读；`resolve(identity)` 设置正式身份 | auth-offline（已绑定离线账号 → 活动 IGP） |
| `ProfilePropertiesApplyEvent` | `ProfilePropertiesApplySupport.apply/applyAsync` | `@AwaitingEvent`；`properties` 可改 | profile-skin（注入 textures） |
| `LoginProfileReplaceEvent` | `LoginProfilePacketReplacer.initFields` | `@AwaitingEvent`；`profile`、`modified` | 默认监听（NORMAL）、backend（LATE）、floodgate（LAST） |
| `ServerLoginSuccessEvent` | `ServerLoginSuccessPacketReplacer.write` | `@AwaitingEvent`；`rewritePacket`、`uuid`、`username`、`properties` | 当前无生产监听者（仅测试）；事件后记录 `loginSuccessIdentity`/`markLoginSuccessSent` |
| `UserAttachedEvent` | `VelocityHyperZoneUserService.attachUser` | `@AwaitingEvent`；`profile: User` | profile-skin、backend compensator |
| `InGameProfileLookupEvent` | `InGameProfileSyncService.addMissingInGameProfiles`（`/hzl sync`） | `@AwaitingEvent`；`contribute(candidate)` | floodgate/offline/yggd 反查监听器 |
| `VServerJoinEvent` | outpre `publishWaitingAreaJoinEvent` / backend `fireJoin` | 进入等待区/认证服 | `PlayerAreaLifecycleListener`、`OfflineWaitingAreaEventListener` |
| `VServerAuthStartEvent` | `LoginManager.dispatch`（claims 前） | 通知认证开始；监听器异常仅记日志 | 无生产监听者 |
| `WaitingAreaEnter/LeaveEvent`、`GameAreaEnter/LeaveEvent` | `PlayerAreaLifecycleListener` | 仅提示性（`reason`: AUTH_REQUIRED/VERIFIED/EXIT_REQUEST/DISCONNECT/DIRECT_JOIN） | 无生产监听者 |
| `TableSchemaEvent` | `HyperZoneLoginMain.fireTableSchemaCreateAll()`（`CREATE_ALL`，模块注册后）；`DatabaseManager.dropTables()`（`DROP_ALL`，无调用者） | 模块建/删表 | 各模块表管理器（CREATE_ALL 幂等检查） |
| 模块私有事件 | `ProfileSkinPreprocessEvent`、`EntryRegisterEvent` 等 | 模块内部 | 模块内监听 |

## 5. 身份与数据模型（强约束）

### 5.1 三层对象与字段边界

| 对象 | 字段/能力 | 禁止 |
|---|---|---|
| `HyperZoneCredential` | `channelId`、`credentialId`、`getBoundUserUUID()`、`getSuggestedGameUuid()`、`getRegistrationName()`、`withRegistrationName(new): HyperZoneCredential?`（默认 null=不支持 rename）、`validateBind`、`bind`、`unbind`（默认抛 `UnsupportedOperationException`）、`onConsumed`、`IPropertiesHolder` | 携带/选择/写入 `InGameProfileCandidate`；attach/bind 中扫描凭证推导游戏身份；rename 时篡改正式绑定 |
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
- 模块表：`offline_auth`（17 列，name/user_uuid/email 唯一）、`entry_<entryId小写>`（id/name/uuid/pid，unique(name,uuid)）、`floodgate_auth`（id/name/xuid 唯一/user_uuid 唯一/game_uuid 可空）、`skin_cache`/`skin_profile`（user_uuid PK、skin_id FK；表定义在 `profile-skin/api/db`）。均以 `tablePrefix` 前缀化；`TableSchemaEvent.CREATE_ALL` 在模块注册后触发，模块仍会在 `register()` 自行建表；`data-merge` 独立部署镜像表在 `merge/api/db`。
- 迁移 `LegacySchemaMigrator`：`profile`→`hzl_user`；`profile_id`→`user_uuid`（`in_game_profile`/`binding_code`/`skin_profile`/`offline_auth`/`floodgate_auth`）；删旧 `in_game_profile` 渠道/时间列；旧 `hzl_user.name/uuid` 迁为 IGP 后删列。旧表定义只能在 `database/migration`。
- DB 分层（AGENT.MD §12）：核心表在 `api/.../db/table`；velocity `database/helper` 只单表 CRUD（`UserDatabaseHelper`、`InGameProfileDatabaseHelper`、`BindingCodeDatabaseHelper`/`BindingCodeStore`）；跨表编排只在 `VelocityHyperZoneUserService`。`DatabaseManager` 持 Hikari + Exposed，`executeTransaction` 唯一事务入口；SQLite 单连接 WAL。`onDisable` 会调 `disconnect()`；`dropTables()` 仍无生产调用；`runClaims` 已移到 `claimExecutor`（默认单线程 daemon）执行，但 claim 内仍是同步 DB I/O。

### 5.3 业务规则

- `getUserByName`/`getUserByGameUuid`：查 IGP 表 distinct userUUID，>1 只 warn 取第一条。`getActiveInGameProfile`：指针无效/缺失时取该 User 第一条 IGP 并**写回修正指针**（读带写副作用 ⚠️）。
- 绑定码（`UserBindingCodeService`）：`generate/gen/create`（需已 attach；每 User 一个码，已有复用；10 位 `23456789ABCDEFGHJKLMNPQRSTUVWXYZ`，10 次重试）；`use <code>`：未 attach → 要求会话已有已提交凭证（认证成功但未绑定 User 的 `VERIFIED_UNBOUND` 场景会保留凭证，`/register` 待绑定也会保留）→ `bindSubmittedCredentials`（校验已绑冲突/`validateBind`/`bind`/`onConsumed`）→ `consume(code)` → `attachUser`；无凭证 → `bindcode.use.no-credentials`（提示先完成认证）；已 attach → `mergeUsers(current -> target)`（固定方向：模块 `UserMergeHandler.migrateUserBindings` → IGP `reassignUser` → target 无 active 则沿用 source active → 绑定码迁移/清理 → 删 source User）→ attach target → consume。过期由 `core.bindingCode.expireMinutes` 判定；消息走 i18n key（已无硬编码 fallback）。
- `/unbind`：见 §4.7；`/reUUID` 已移除，UUID 冲突引导 `/bindcode use`。
- `/rename`：已按 AGENT.MD §3 重构——仅等待区、未 attach、存在待建档上下文、通过 `getCreateBlockedReason` 校验；更新会话 `registrationName` + `replaceCredential`（`withRegistrationName`）+ fire `LoginRenameEvent`；失败回滚临时状态；成功后仅 `triggerVServerReJoinForPlayer(source)` 重试发起者本人；不创建 User、不写绑定、不 attach。offline/yggd/floodgate 均支持 `withRegistrationName`。
- 缓存：`VelocityHyperZonePlayer` 会话级缓存（attach 写、断线清）；`userService` 无长期缓存；`LoginManager` 凭证/冲突集合按 channel/player 维护（⚠️ `notifiedReadyPlayers`/`lastReadyConflictPlayerIds` 断线不清）。

## 6. 网络注入、反射与 vServer 细节

- **注入点**：`VelocityNetworkModule.install` 用 `VelocityInternalAccess` + `FuzzyLookup` 反射替换 `ConnectionManager` 的 `serverChannelInitializer`（客户端）与 `backendChannelInitializer`（后端）holder；`HZLServerChannelInitializer` 在 `"handler"` 前挂 `NettyLoginSessionHandler`、pipeline 末尾挂 `ServerLoginSuccessPacketReplacer`，并通过 `ListenerBoundEvent` 补注入既有 endpoint（`SeverChannelAcceptAdapter`，⚠️ 先 fire 再挂 initializer 的竞态未验证）。`HZLChannelInitializer` 实现 `BackendChannelHandlerRegistry`，`api.net.backendChannelHandlers` 暴露给模块（helper-chatsession 注册 `h2l_chat_session_killer`）；`HZLServerChannelInitializer` 通过 `api.net.clientChannelHandlers` 暴露客户端 handler 注册与 `deferLoginHandlerUntilActive()`（compat-raknet 调用后，登录 handler 由 `h2l_deferred_login_installer` 在 `channelActive`/首个 `channelRead` 插入到 `"handler"` 之前；由于 Raknetify2 在初始化阶段已把 `raknetify-velocity-event-listener` 插到 `"handler"` 前，最终顺序为 `raknetify listener → h2l_login_handler → handler`）；同名 register 覆盖。`VelocityNet.UNSUPPORTED` 注册/延迟请求时抛 `UnsupportedOperationException`。
- **outpre 桥接**：`OutPreBackendBridge` 自建 `VelocityServerConnection` + 真实 Netty 连接（经包装后的 backend initializer）；阶段 `IDLE→CONNECTING→LOGIN→CONFIG→PLAY_READY`；`OutPreBridgePacketQueue` 按 requiredPhase 缓存/retain/release；`OutPreBackendBridgeSessionHandler` 直接应答 `LoginPluginMessagePacket`、丢弃 `UpsertPlayerInfoPacket`、处理 1.20.2 config ack 与 `StartUpdate/FinishedUpdate` 释放；`OutPreClientBridgeSessionHandler` 处理等待区聊天/命令输入与释放回 Velocity（`releaseToVelocity`）。⚠️ bridge 解析 forwarding 版本只读 1 字节，与 `LoginProfilePacketReplacer`（32 字节签名+VarInt）不一致；outpre <1.20.2 把客户端 handler 设为 `StateRegistry.LOGIN` 的兼容性未验证。
- **反射/兼容**：`VelocityInternalAccess` 集中访问 `VelocityServer.cm`、`ConnectionManager.*`、`ConnectedPlayer.profile/connectionInFlight/connectedServer`、`VelocityServerConnection.connection`、`InitialLoginSessionHandler.inbound`、`LoginInboundConnection.*`、`PlayerDataForwarding.createForwardingData`、`MinecraftEncoder.setState` 等；`FuzzyLookup` 按候选名反射字段/构造器；`AsmReflectUtil`/`readVarInt`/`createPingSessionHandler`/`invokeInitChannel` 当前无生产调用。official vs CTD 由 `src/official/kotlin` / `src/ctd/kotlin` 的 `VelocityLoginCompatibilityProvider` 切换（CTD 额外 `playerRegistry.finalizeLogin`）。升级 Velocity/CTD 时这些字段/构造器是首要风险点；仓库无 `ref/` 源码，按 AGENT.MD §9 不得查 Gradle 缓存找源码。
- **`LimboVServer`**：`isLimboLoginServer(serverInfo)` 读取 `core` 配置的 `is-limbo-backend`、`mode`、`outpre.auth-label`（或 `auth-host:auth-port`）/`backend.fallback-auth-server`，与目标 server 名忽略大小写比较。helper-chatsession 内有一份重复实现（未 trim host）。⚠️ 使用真实等待服/真实 outpre 认证服时需 `is-limbo-backend=false`，否则会跳过 `LoginProfilePacketReplacer` 档案替换；使用外部 limbo 时需关闭 `modules.backend-nanolimbo=false` 并自行监听 `auth-host:auth-port`。

## 7. 认证模块

### 7.1 auth-offline（`subplugin/auth-offline/`）

- **入口/配置**：`AuthOfflineBootstrap`→`AuthOfflinePlugin`（独立，加载 angus-mail/googleauth）或内置 `OfflineSubModule`（`modules.authOffline`）；渠道 id `offline`。配置 **`auth-offline.toml`**（根 `main`/`match`，45+ 项；⚠️ 非 README 的 `offline-auth.conf`；未注册 `HZLConfigRegistry`，改配置需重启）。
- **表** `${prefix}offline_auth`（17 列：id/name/password_hash/hash_format/user_uuid/email/recovery_*/login_fail_count/login_blocked_until/session_*/totp_secret；name、user_uuid、email 唯一；`user_uuid` 非空 FK→hzl_user）。pending 注册只存内存 `PendingOfflineRegistrationManager`。
- **密码**：`plain`/`sha256`（无盐单轮）/`authme`（仅 `$SHA$salt$hash` = `sha256(sha256(pw)+salt)`）；写入一律无盐 sha256；登录不自动升级；未知格式回退 sha256。5 次密码错锁 300s；TOTP 失败不计 failCount、无锁定；TOTP 密钥明文入库；`usedCodes` 仅内存防重放。
- **注册**（`/register <pw> <confirm>`，需 2 参数）：`canCreateUser` 通过 → `createUser` + 写 `offline_auth` + `submitCredential` + `overVerify`；已 attach 且 `canBind()` → `bindExistingProfile`（不 submit/overVerify）；否则 pending + `register.bind-pending`，后续 `/rename` 或 `/bindcode use` 落库。
- **登录**（`/login <pw> [code]`、`/login as <user> <pw> [code]`）：`OfflineHyperZoneCredential`（`channelId=offline`、`credentialId=pendingId ?: normalizedName`、`getSuggestedGameUuid` 受 `pass-offline-uuid` 控制=标准 `OfflinePlayer:<name>`、`withRegistrationName` 只改 pending 名称）→ submit + overVerify。
- **邮箱恢复**：`/email add|change|show|recovery|code|setpassword`；恢复码 6 位（去 0/1/I/O）、15min 过期、冷却 120s、3 次尝试、通过后 10min 改密窗口；投递 `LOG`（默认）或 `SMTP`（`main.email.smtp.*`）。⚠️ `/email recovery` 按邮箱找账号，但 `/email code`/`setpassword` 按当前玩家解析，连接名≠离线账号名时无法完成恢复。
- **short session**：`main.session.*`（默认关闭）；`tryAutoLoginPrepare` 校验时间+IP；⚠️ `bindIp=true` 且 `sessionIp` 为空时 fail-open；`tryAutoLogin` 无调用方。
- **命令**（7 条，Player-only、无权限）：`login/l`、`register/reg`、`changepassword/cpass|changepass`、`logout`、`unregister/delaccount`、`email/mail`、`totp/2fa`；参数按空白切分（含空格密码不可用）。
- **事件**：`OpenPreLoginEvent`（离线判定已修正 host 匹配方向；null UUID 仅 `match.uuid.zero=true` 才判离线）、`LoginHandleRequestEvent`（`auth-offline:auto-session`）、`VServerJoinEvent`（join prompts）、`InGameProfileLookupEvent`、`ResolveLoginSuccessIdentityEvent`（`OfflineLoginIdentityResolveListener`：仅 `!isOnlinePlayer`，按登录名查 `offline_auth` 绑定 → `getActiveInGameProfile`，供等待区桥接 success 前预解析正式身份）、`TableSchemaEvent`、`AuthenticationFailureEvent`（所有 reason 都发，safe 侧按 `AuthFailureReasonPolicy` 仅计凭证错误）、`UserMergeHandler("auth-offline")`。
- **i18n**：`messages/auth-offline/{en_us,zh_cn}.toml`（en/zh 一致，无 fallback）；`formatDuration` 等已补全；部分入口改用 `CommandSource?` 渲染玩家 locale，仍有按名渲染入口。
- **本轮修复**：`/logout` 清理会话 + `resetVerify` + 断线；`resolveEntryByPlayer` 对待绑定凭证不再按名称回退；pending registration 支持 `/rename`（`PendingOfflineRegistrationManager.rename`）；配置注册 `HZLConfigRegistry` 并指纹热重载；邮箱发送器可重载；消息/注释补齐。
- **已知问题**：`/email recovery` 按邮箱找账号但 `/email code`/`setpassword` 按当前玩家解析，连接名≠离线账号名时仍无法完成恢复；`submitCredential` 已有凭证异常路径、注册失败残留等需实机复核；邮件 `%minutes%` 少 1 分钟；测试 5 类 33 例。

### 7.2 auth-yggd（`subplugin/auth-yggd/`）

- **入口/配置**：`AuthYggdBootstrap`→`AuthYggdPlugin`→`YggdrasilSubModule`（独立/内置）；渠道 id 每 Entry 一个 `yggdrasil:<entryId>`。配置 `auth-yggd.toml`（`debug`、`linkGroups` 默认 `{"offical":["mojang","littleskin"]}`）+ **`auth-yggd/*.toml`**（每 Entry 一份；⚠️ 非 README 的 `entry/`；首次仅当目录不存在时生成 `mojang.toml`/`littleskin.toml`/`elyby.toml`/`example/example.toml`；已有目录不补建；`example` 子目录跳过）。
- **Entry 字段**：`id`、`name`、`yggdrasil.url`（`{username}`/`{serverId}`/`{ip}`）、`yggdrasil.passYggdrasilUuidToProfileResolve`(true)、`yggdrasil.timeout`/`retry`/`retryDelay`（已读取：connect ≤5s、read=timeout、retry 次数/延迟生效）、`yggdrasil.proxy.*`。表：动态 `${prefix}entry_<entryId小写>`（id/name/uuid/pid，unique(name,uuid)）。模块配置新增 `first-batch-fallback`(true)、`total-timeout`(10000ms)。
- **流程**：① `OpenStartAuthEvent`（仅 `isOnline`）→ `AuthListener` 记 pending 并立即 `startYggdrasilAuth`（IO 协程）；② `LoginHandleRequestEvent`（在线且未 attach）→ claim `auth-yggd:waiting-area` 等待预启动结果；无缓存且无进行中任务时重启验证（`/hzl re`、`/rename` 后重试）；**阻塞回落等待区后的自动重派发（`mode!=backend && source==onAuthServerJoined` 且 `attemptedChannels` 已含该 channel）直接返回 failed，不重复发请求**；显式重试（`outpre-rejoin` / `backend-auth-hold`）仍会重新验证；③ 两批验证（`YggdrasilRemoteAuthService`）：按客户端登录名/UUID 查各 Entry 表找候选 → 第一批仅已有记录 Entry，成功则 `validateFirstBatchProfile`；失败/校验失败时若 `first-batch-fallback=true` 则回退第二批全量并发（`ConcurrentAuthenticationManager`，总超时 `total-timeout`，首个成功短路）；**不再向玩家发送第一批次失败提示**（多入口时避免出现在绑定/改名引导之后；仅调试日志，最终结果统一由 `YggdrasilAuthResult` 表达）；④ `YggdrasilCredentialService.prepareCredentialForSuccessfulAuth` 只读准备（不建 User/不写 entry）；`commitPreparedAuth` 在提交点显式 create/update；`canCreateUser=false`→未绑定凭证（核心 `VERIFIED_UNBOUND`；`runClaims` 保留该凭证供 `/rename`、`/bindcode use`）；⑤ 成功 → fire `ProfileAuthenticatedEvent`（profile-skin 预处理）→ `finalizePreparedAuth` 返回 `LoginHandleResult.success(credential, userUUIDHint)`。
- **凭证** `YggdrasilHyperZoneCredential`：`getRegistrationName`=Yggdrasil 返回名或等待区 rename 覆盖；`getBoundUserUUID`=known ?: 查 entry 表；`bind`=写 entry（成功后清除 `YggdrasilUnbindGuard`）；`unbind`=删当前 entry 行并记录 `YggdrasilUnbindGuard` 抑制 30 分钟（防止 `linkGroups` 自动绑回原 User）；`withRegistrationName` 已实现；`loginMethod` 由 `YggdrasilCredentialService` 按入口配置生成——id=`mojang` 或验证 URL 主机 `sessionserver.mojang.com`/`*.mojang.com` → `YGGDRASIL_OFFICIAL`，否则 `YGGDRASIL_SKIN_SITE` 且 `detail`=入口配置 `name`（空则回退 entryId）；`withRegistrationName` 保留入口信息。
- **联动**：`linkGroups` 可按 UUID 跨入口查找已有 User；`EntryBindingStore` 拆出只读查询与显式写入，准备阶段只读、`commitPreparedAuth` 提交点写 entry，避免孤儿 User/提前绑定。
- **失败**：`AuthenticationFailureEvent`（REMOTE_REJECTED/TIMEOUT/NO_PROVIDERS；`providerId=null`）；`YggdrasilFailureReason` 结构化原因，消息 `reason { ... }` 双 locale 覆盖所有原因。
- **本轮修复**：`VServerJoinEvent` 重新注册等待区上下文；`LoginHandleRequest` 支持重试；**`attemptedChannels` 跳过自动重派发重复验证**（断线清理；避免“先通过、后失败”和重复 `verified-unbound`）；协程异常兜底 `AuthTaskFailed`；`total-timeout` 默认 10s < dispatch 12s；`withRegistrationName`；准备阶段只读 + 提交点写库；`pendingContexts` 消费后保留上下文以便重试；断线竞态改为 `getByChannelOrNull` 可空查询、取消任务不缓存失败结果、离线时清理缓存并终止 claim。
- **已知问题**：`/hzl re`/`/rename` 重试时序、真实 Yggdrasil 服务与两批超时行为待实机验证；测试 6 类 18 例（新增 `YggdrasilUnbindGuardTest` 2 例、`YggdrasilCredentialServiceTest` 联动组抑制与解绑清除 2 例；`YggdrasilMessageResourcesTest` 断言首批失败提示已移除、玩家失败原因不含英文技术细节；`AuthListenerTest` 断言自动重派发不重复验证、显式重试仍验证）。

### 7.3 auth-floodgate（`subplugin/auth-floodgate/`）

- **入口/配置**：`AuthFloodgateBootstrap`→`AuthFloodgatePlugin`（需主插件 + `floodgate`）→`FloodgateSubModule`；渠道 id `floodgate`；内置 spec `requiredPluginIds=["floodgate"]`。配置 **`auth-floodgate.toml`**（⚠️ 非 README 的 `floodgate-auth.conf`）：`stripUsernamePrefix`(true)、`passFloodgateUuidToProfileResolve`(true)、`autoBindLinkedUuid`(true)、`debug`(false)。表 `${prefix}floodgate_auth`（id/name/xuid 唯一/user_uuid 唯一/game_uuid 可空）。
- **识别**：`FloodgateApiHolder.resolveLoginIdentity(userName, playerIp)` 用 `api.players` 候选名（username/javaUsername/correctUsername 及去前缀）匹配登录名，优先 IP 匹配，唯一候选回退；返回 `(correctUsername, correctUniqueId, xuid)`。
- **流程**：① `OpenStartAuthEvent`（`FloodgateOpenStartAuthListener`，MAX）：识别 → `acceptInitialProfile` 记 `FloodgateSessionHolder` 并确保登录期 `HyperZonePlayer`（`getByChannel` → `create(channel, name, uuid, isOnline=true)`；失败移除 session 并返回 `Failed`）；② `VerifyInitialGameProfileEvent`（`FloodgateGameProfileListener`）：再次识别/记会话，成功 `pass=true` 放行核心 remap 校验；③ `LoginHandleRequestEvent`（`FloodgateVServerAuthListener`，MAX，claim `auth-floodgate:primary`）：同步 `complete(channel, player, playerName)`：无会话→failed；`reconcileExistingBinding`：已有 XUID 绑定且 `autoBindLinkedUuid` 时若 game UUID 属于其他 User → 返回 `bindingConflict` 拒绝（不再静默 merge），否则显式更新 name/gameUuid；无 XUID 绑定 → 若 `FloodgateAutoBindGuard` 抑制命中则跳过自动绑定，否则按 Floodgate UUID 找已有 User 并自动写 `floodgate_auth`；否则 `createAndBindProfileIfAllowed`（`canCreateUser`→`createUser`+`repository.create`+`updateGameUuid`）；仍无 User → **提交未绑定的 `FloodgateHyperZoneCredential`（`knownUserUUID=null`，`passed=true`，保留 session）**，由核心 `overVerify` 发 `VERIFIED_UNBOUND`；玩家随后可用 `/rename`（`complete` 读取 `loginPlayer.registrationName` 作为待建档名并重试）或 `/bindcode use`（绑定凭证后 attach）；成功 → `FloodgateHyperZoneCredential`（含 `withRegistrationName`/`unbind`/`bind`），移除 session，返回 success；`unbind` 成功删除 XUID 绑定后记录 `FloodgateAutoBindGuard` 抑制 30 分钟（防止按 Floodgate UUID 自动绑回原 User），`bind`/建档成功清除；`source==onAuthServerJoined` 的自动重派发若 `attemptedChannels` 已含该 channel 则直接 failed，不重复 complete；④ `LoginProfileReplaceEvent`（`FloodgateLoginProfileReplaceListener`，`PostOrder.LAST`）：`authChannelId=="floodgate"` 时未 attach→临时档案；已 attach→`getApplyGameProfile()`；⑤ `InGameProfileLookupEvent`（`FloodgateProfileLookupListener`）、`UserMergeHandler("auth-floodgate")`。
- **本轮修复**：`acceptInitialProfile` 显式确保登录期 `HyperZonePlayer`；`FloodgateAuthRepository` 拆 `create`/`updateEntryName`/`updateGameUuid`/`deleteByXuid` 等单表操作；`complete` 显式处理既有 XUID 绑定冲突（`bindingConflict`，不再静默 merge；提示改为联系管理员，不再误导 `/bindcode`）；**建档冲突（名称/UUID 冲突无法自动建档）由“直接失败无凭证”改为提交未绑定凭证并保留会话**，修复 `/bindcode use` 报“当前没有可绑定的认证凭证”与 `/rename` 报“多个待建档凭证上下文”；`complete` 使用 `registrationName` 让 `/rename` 生效；`FloodgateVServerAuthListener` 自动重派发跳过重复 complete；移除 `create-blocked` 消息与 `FloodgateMessages.createBlocked`；配置注册 `HZLConfigRegistry`；消息按 `CommandSource?` 渲染；`acceptInitialProfile` 失败移除 session。
- **登录方式**：`FloodgateHyperZoneCredential` 默认 `FLOODGATE_INTERNATIONAL`；核心 `ClientTypeMarkerHandler` 观察 GN 扩展发送的 `hzl:client-type=netease` 后调用 `HyperZonePlayer.updateLoginMethod(FLOODGATE_NETEASE)`（覆盖凭证默认值，供 ipjoin 广播使用）。
- **皮肤（A+B）**：`FloodgateSkinListener` 在 `FloodgateSubModule.register` 创建并注册——① 通过 Floodgate 2.2.5 `FloodgateApi.eventBus.subscribe(SkinApplyEvent)` 接收 Geyser 上传的 Bedrock 皮肤（跳过 cancelled/linked/重复值）；② 在 `GameAreaEnterEvent` 读取 `FloodgatePlayer.getProperty("skin_uploaded")` 兜底，并延迟 0.5/1.5/3/5s 重试；③ 将 `textures` 写入代理玩家 `GameProfile.properties`（`Player.setGameProfileProperties`），并 fire `ProfileAuthenticatedEvent(entryId="floodgate", serverUrl="floodgate")` 送入 profile-skin；④ 按 `loginIdentity.uuid`（Floodgate UUID）匹配玩家，兼容 HZL 改写代理 UUID；`onDisconnect`/`ProxyShutdownEvent` 清理订阅与状态。Floodgate API 依赖已升级 `2.2.5-SNAPSHOT`。
- **已知问题**：Floodgate 真实注入顺序（是否触发 `OpenStartAuth`/`VerifyInitial`）仍需实机验证；`complete` 成功即移除 session，attach 失败后 `/hzl re` 不再识别；绑定冲突（既有 XUID 绑定指向其他 User）仍无凭证，只能管理员处理；皮肤兜底轮询与真实 Geyser 上传时序待实机验证；测试 4 类 28 例（含 `FloodgateSkinListenerTest` 5 例、`FloodgateAutoBindGuardTest` 2 例、`FloodgateAuthServiceTest` 解绑抑制/清除 2 例）。

### 7.4 认证模块对比与接入清单

| | auth-offline | auth-yggd | auth-floodgate |
|---|---|---|---|
| 渠道 id | `offline` | `yggdrasil:<entryId>` | `floodgate` |
| 认证方式 | 玩家命令 `/register` `/login`（或 session claim） | `OpenStartAuth` 自动验证 + claim 等待结果 | `OpenStartAuth`/`VerifyInitial` 识别 + claim 同步 complete |
| 配置 | `auth-offline.toml` | `auth-yggd.toml` + `auth-yggd/*.toml` | `auth-floodgate.toml` |
| 表 | `offline_auth` | `entry_<id>` | `floodgate_auth` |
| `withRegistrationName` | ✅（仅 pending） | ✅ | ✅ |
| 失败是否提交凭证 | 否 | 视路径（未绑定会提交后清；自动重派发跳过重复验证） | 建档冲突会提交未绑定凭证并保留会话；绑定冲突/异常否 |
| 登录方式 | `OFFLINE` | 官方/皮肤站（`detail`=入口 `name`） | 国际基岩版；GN 标记覆盖为网易基岩版 |

**新认证模块 checklist**：`compileOnly(:api)` + velocity-api；实现 `HyperSubModule.register(api)`：`credentialChannelRegistry.registerChannel(id)`；`HyperZoneModuleMessageResources.copyBundledLocales(dataDir, ns, classLoader)`；建表 + 监听 `TableSchemaEvent`；注册 `UserMergeHandler`；监听 `OpenPreLoginEvent`/`OpenStartAuthEvent`/`VerifyInitialGameProfileEvent`/`LoginHandleRequestEvent`/`InGameProfileLookupEvent`/`AuthenticationFailureEvent`；实现 `HyperZoneCredential`（含 `withRegistrationName` 若要 `/rename`、`unbind`）；认证成功返回 `LoginHandleResult.success(credential)` 或手动 `HyperZoneCredentialFlowProvider.get().submitCredential + overVerify`；内置需 `EmbeddedModuleRegistry` 加 spec + `ModulesConfig` 加开关；消息走 `HyperZoneMessageServiceProvider.get()`，提供 `messages/<ns>/{en_us,zh_cn}.toml` 与 `config-comments/<ns>/*`；失败/等待区给下一步引导（AGENT.MD §8.2/§8.3）。

## 8. 功能模块

### 8.1 safe（`subplugin/safe/`）

- **入口/配置**：`SafeBootstrap`→`SafePlugin`→`SafeSubModule`（独立/内置 `modules.safe`，默认 true）；配置 **`safe.toml`**（注册 `HZLConfigRegistry`，`/hzl reload` 热重载，`SafeConfigSnapshot` 每次判定从缓存读取）；无命令/表。
- **顺序**（`PreLoginGuardListener`，priority `Short.MAX_VALUE`，先于玩家创建）：用户名校验 → auth-failure 冷却 → IP 冷却 → strict 判定/全局限流 → IP 限流 → IP 并发槽位；拒绝设 `allow=false`+`disconnectMessage`。
- **默认阈值**：全局 80/10s；IP 8/10s；IP 并发 3；IP 冷却 3 次/60s→300s；strict 120/15s 触发、保持 90s（严格限流 30/10s、4/10s）；认证失败 4 次/300s→600s；用户名 3–16、`^[A-Za-z0-9_]+$`。
- **算法**：滑动窗口日志（加锁）+ 周期清理/容量上限（淘汰最旧）；`IpCooldownManager` 按 IP 记 violation（加锁 + 有界清理）；`StrictModeController` 记录当前尝试后判断；`IpConcurrentOnlineGuard` 按 channelId + 传入 `Channel` 幂等预约，自动监听 `closeFuture` 释放并在计数前 prune 已关闭连接，`DisconnectEvent`/拒绝路径仍幂等释放；`SafeIpUtil` 归一化 IP 字面量（IPv6 压缩/展开形式共享配额）。
- **认证失败联动**：监听 `AuthenticationFailureEvent` → 仅 `INVALID_CREDENTIALS`/`TOTP_INVALID` 计入 IP 冷却（`AuthFailureReasonPolicy`）；后续 `OpenPreLoginEvent` 先查 auth-failure 冷却。Floodgate/在线模式绕过 `OpenPreLoginEvent` 时由 `BypassGuardListener` 在 `LoginEvent` 兜底执行冷却/限流/strict/并发检查。
- **本轮修复**：限流/冷却状态加锁 + 周期清理 + 容量上限；并发槽位按 channel 幂等预约/释放；Floodgate/在线模式兜底防护；认证失败原因过滤；配置热重载；消息双 locale。
- **已知问题**：非法正则/阈值仍无校验（运行时正则异常需捕获）；`BypassGuardListener` 仅监听 `LoginEvent`/`DisconnectEvent`，极端连接生命周期可能泄漏槽位（需实机观察）；测试 5 类（并发/限流/冷却/EntryGuard/消息）。

### 8.2 data-merge（`subplugin/data-merge/`）

- **入口/配置**：`DataMergeBootstrap`→`DataMergePlugin`→`MergeSubModule`（独立/内置 `modules.dataMerge`，默认 **false**）；命令 `/hzl-merge ml|am`（`hyperzonelogin.admin`，`AtomicBoolean` 互斥，**异步单线程执行**，命令立即返回，完成/失败通过消息回报；日志每次覆盖 `data-merge/merge-ml.log` / `merge-am.log`）。配置实际为 **`data-merge/multilogin.toml`、`data-merge/authme.toml`**（每次迁移重新读取；⚠️ README 仍写旧名）。
- **ML 迁移**（MultiLogin v3，H2/MySQL）：`multilogin_in_game_profile_v3` → `hzl_user`+`in_game_profile`（显式 `findProfileIdByUuid`，再 `findProfileIdByNameLower`）；`multilogin_user_data_v3` → `entry_<serviceIdMapping[serviceId] ?: ml_<id>>`（默认 `1→mojang`；按渠道 UUID 匹配，不按 name 覆盖；同 UUID 跨 user 记 conflict）；`floodgate-service-ids` 命中走 `floodgate_auth`（要求 online_uuid MSB=0，xuid=LSB，不写 game_uuid）；`whitelist` 导出到 `data-merge/merge-ml-whitelist.txt` 并计入汇总；非 16 字节 UUID 静默跳过。
- **AM 迁移**（AuthMe，SQLite/MySQL）：`authme(username, realname, password)` → profileName=`realname`（非空优先）；offlineAuthName=`Locale.ROOT` 小写；profileUuid=`UUID.nameUUIDFromBytes("OfflinePlayer:<lowercased>")`（与 auth-offline 一致）；密码仅 `$SHA$salt$hash`→authme、64 位 hex→sha256，其余整行跳过（`invalidPasswordFormat`）；写 `offline_auth` 按 user_uuid→name 查重/更新/冲突；email/TOTP 不迁移。
- **本轮修复**：AM 离线 UUID 小写一致；ML entry 按 UUID 匹配；whitelist 导出；`/hzl-merge` 异步 + 失败原因 i18n；目标表结构本地镜像（`merge/api/db/MergeTargetTables.kt`，独立部署不再依赖 auth 模块类）；运行库补 sqlite/mysql/h2 驱动；`SchemaUtils.create` 替代弃用 API；`MergeUserWriter` 拆 UUID/name 查询。
- **已知问题**：ML name_lower 兜底仍可能合并同名不同 UUID；`MergeUserWriter` 新建 User 不走 `remap` 规则；无 dry-run/回滚；真实 MultiLogin/AuthMe schema 与 MySQL/SQLite 方言待实机验证；测试 8 例（命令/表名/AM UUID）。

### 8.3 profile-skin（`subplugin/profile-skin/`）

- **入口/配置**：`ProfileSkinBootstrap`→`ProfileSkinPlugin`→`ProfileSkinSubModule`（独立/内置 `modules.profileSkin`，默认 true）；配置 `profile-skin.toml`（不热重载，启动快照）；表 `skin_cache`、`skin_profile`（`profile-skin/api/db`）；测试 6 类。
- **配置**（⚠️ README 过时）：`preferUpstreamSignedTextures`(true)、`trustedSignedTextureEntries`(setOf("mojang", "floodgate"))、`restoreUnsignedTextures`(true)、`mineSkin.method`(URL|UPLOAD，默认 URL)、`mineSkin.apiVersion`(V2|LEGACY_V1，默认 V2)、`mineSkin.retryUploadOnUrlReadFailure`(true)、`mineSkin.urlEndpoint`/`uploadEndpoint`（默认 `https://api.mineskin.org/v2/generate`）、`mineSkin.timeoutMillis`(15000)、`mineSkin.userAgent`、`proxy.*`、`debug`、`cacheRetentionDays`(30)。**没有 `enabled`**（由 `modules.profile-skin` 控制）。
- **真实触发链**：auth-yggd（登录认证）与 auth-floodgate（Floodgate 皮肤到达）fire `ProfileAuthenticatedEvent` → `ProfileSkinAuthenticatedListener` 提取 textures/url/model 并 fire 模块私有 `ProfileSkinPreprocessEvent` → `ProfileSkinService.onPreprocess` 决策：受信任 entry 的 signed 上游（`preferUpstreamSignedTextures`）直接缓存/采用（`floodgate` 在代码中始终视为受信任上游，不走 MineSkin）；非受信任 entry 的 signed 强制修复（无视 `restoreUnsignedTextures`）；未签名且 `restoreUnsignedTextures` → 修复；修复先查 `skin_cache` 同源（`sourceHash=SHA-256(url|model)`），未命中调 MineSkin（URL 失败特定 400 重试 upload）；成功缓存并要求 value+非空 signature；失败 fallback 保留可用上游/未签名纹理，`sourceCacheEligible=false`。结果记 `pendingSkinBindings`；已 attach 立即绑 `skin_profile`，否则等 `UserAttachedEvent`。
- **注入**：`ProfileSkinService.onApply(ProfilePropertiesApplyEvent)` 只读 `ProfileSkinRuntimeCache`（预处理 `markResolved` 或 attach 阶段 `preload` 后台查库），不再在事件循环查 DB；`ProfileSkinSelfReplayService` 在预处理/`PlayerFinishConfigurationEvent` 用 **`loginSuccessIdentity`** 发 self `ADD_PLAYER`（符合 AGENT.MD §2.1）；配置完成后的 replay 延迟 100ms 执行，确保核心 `PlayerGameModeTracker` 已从目标服 JoinGame/PlayerInfo 观察到真实 gameMode，构造玩家列表包时使用真实 gameMode（避免 ADD_PLAYER 默认 0 覆盖旁观模式导致无法穿墙）。
- **Floodgate 晚到更新**：`entryId=floodgate` 且玩家已 attach 时，`onPreprocess` 不发送“处理中/就绪”聊天提示，缓存纹理后调用 `ProfileSkinUpdateBroadcaster`；广播器通过 `getApplyGameProfile()` 取合并后的档案（含 runtime cache），更新代理玩家属性，并仅向已 attach 且 `currentServer` 存在（PLAY）的在线玩家发送 `UpsertPlayerInfoPacket`（≥1.19.3）或 `LegacyPlayerListItemPacket`（1.8–1.19.2）。包构造抽到 `ProfileSkinPlayerInfoPackets`，与 self replay 共用；gameMode 由 `PlayerGameModeTracker.gameModeFor(profile.id)` 提供（默认 0 仅作兜底）。
- **合并**：`UserMergeHandler("profile-skin")` → `ProfileSkinBindingService.migrateUserBindings`（target 已有绑定则保留 target 并删 source 关联/清理孤儿缓存，否则移动绑定）。
- **本轮修复**：`skin_cache`/`skin_profile` 拆单表 repository + `ProfileSkinBindingService` 编排；孤儿缓存启动清理（可复用来源缓存按 `cacheRetentionDays` 淘汰）+ 替换/解绑清理；`insert` 失败不绑定假 skinId；未签名纹理不落正式缓存（仅会话内 fallback）；MineSkin 默认 V2，支持 LEGACY_V1 请求/响应、URL→UPLOAD 重试；`onApply` 只读内存缓存；`self replay` 用 `loginSuccessIdentity`。
- **脱离 GN 独立运行（2026-12-22 检查）**：无 GeyserNetease 编译/类/插件依赖；GN 仅通过可选 `hzl:client-type`（无则 loginMethod 保持凭证默认）与 `hzl:skin`（无则 `ProfileSkinReadinessRegistry` 无状态）协作；无 GN 时 `ClientTypeMarkerHandler`（已移至 `floodgate-gn` 的 `FloodgateGnClientHandler`）/`NetEaseSkinChannelHandler` 挂载但不触发，核心皮肤等待按普通 Floodgate 逻辑降级，认证/绑定/皮肤缓存/Floodgate 皮肤不受影响。vc-runtest（无 GN）启动通过。
- **auth-nide8 半合入 auth-yggd（2026-12-30）**：`auth-yggd` 新增 `YggdrasilExternalEntryRegistry`/`YggdrasilExternalEntry`；`EntryConfigManager` 追加外部入口；`YggdrasilRemoteAuthService.runSecondBatchAuth` 先跑自带 Yggdrasil 入口，失败后再跑外部入口（预留预算）；`YggdrasilSubModule` 通过 `onRegister` 动态注册外部入口的 Entry 表/渠道/backend-attempt-list；`YggdrasilCredentialService`/`YggdrasilHyperZoneCredential`/`YggdrasilProfileLookupListener` 支持外部登录方式/渠道元数据。`auth-nide8` 删除原独立 auth/claim/listener/table 代码，只加载 Nide8 配置并注册外部入口（依赖 `hzl-auth-yggd`，`entry_nide8` 复用 auth-yggd Entry 表），解决两个模块并发提示/失败日志重复问题。
- **重复登录与 PostgreSQL（2026-12-30）**：新增 `util/DuplicateLoginPolicy`（官方 `isOnlineModeKickExistingPlayers` 且 online-mode、CTD `isKickExistingPlayers` + `isKickExistingPlayersCheckIp` 反射读取）；`LoginManager.tryLeaveWaiting` 按策略踢出同 HZL User 的旧会话（含绑定账号），旧会话断开文案 `player.profile-conflict-kicked`；关闭时保留原阻止逻辑。核心数据库新增 PostgreSQL：`libs.postgresql=42.7.5`、`DatabaseConfig.postgresql()`、`DatabaseSourceConfig.postgresql`、`HyperZoneLoginMain` `POSTGRESQL/POSTGRES` 分支、`LegacySchemaMigrator` PG `DROP INDEX IF EXISTS`（`legacyDropIndexSql`）、Hikari 仅 MySQL/MariaDB 注入 prepStmt 参数；新增测试 7 例，全量 423。
- **auth-nide8 配置修正（2026-12-30）**：`Nide8AuthConfig` 不再序列化 `url`，只保留 `server-id`/`api-root` 并由 `resolvedUrl` 计算 hasJoined URL；`EntryConfigManager` 校验 32 位 server-id；`velocity/build.gradle.kts` 的 `embeddedModuleProjects` 加入 `:subplugin:auth-nide8`（保证 monolith 打包）；新增 `Nide8UrlTest` 生成配置不含 `url` 断言。
- **auth-nide8 / MC统一通行证模块（2026-12-29）**：新增 `subplugin/auth-nide8` 独立模块（包 `icu.h2l.login.auth.nide8`，复制 auth-yggd 的 EntryTable/凭证/认证流程并改名）；新增 `HyperZoneLoginMethodKind.NIDE8`、`nide8:<entryId>` 渠道、`EmbeddedModuleRegistry.authNide8` + `ModulesConfig.authNide8`；`EntryConfig.Nide8AuthConfig` 增加 `server-id`（32 位）与 `api-root`，`EntryConfigManager.resolveNide8Url` 自动拼 `.../sessionserver/session/minecraft/hasJoined?username={username}&serverId={serverId}{ip}`；默认生成 `auth-nide8/nide8.toml`（name=MC统一通行证，server-id 需用户填）；`ipjoin-broadcast` 加 `login-method-nide8`；新增 `Nide8UrlTest` 2 例。
- **CTD per-server legacy Forge token 校正（2026-12-29）**：`LoginProfilePacketReplacer` 在目标服务器确定后调用 `adjustLegacyForgeClientToken`，按 `effectiveForwardingMode`（CTD per-server 优先）在 LegacyForgeConnectionType 时添加/移除 `forgeClient=true` property（修复 `OutPreAuthSessionHandler.activated` 只能按全局 mode 调 `addGameProfileTokensIfRequired` 的角落）；`ForwardingModeSupportTest` 增加断言。
- **Bukkit 后端配合插件（2026-12-29）**：新增 `backend-companion` 子项目（`hzl-backend-companion`），监听 `hzl:backend-skin`（v1：UUID/name/textures value/signature），用 `PlayerProfile.setProperty("textures",...)` + `setPlayerProfile` 刷新后端侧档案；`profile-skin` 的 `ProfileSkinBackendSync` 在 `ProfileSkinUpdateBroadcaster.broadcastSkinUpdate` 向 `currentServer` 发送该消息；README/迁移说明与 `ProfileSkinBackendSyncTest` 补充。2026-12-29 改为 Bukkit 端：只用标准 Bukkit API + 反射（优先 Paper PlayerProfile，回退 CraftPlayer/NMS GameProfile），编译依赖 Spigot API 1.20.1、`options.release=8`（major 52）、plugin.yml 去掉 api-version，兼容 Spigot/Paper 1.8+ 老版本服务端（1.7 未验证）。
- **复查补漏（2026-12-29）**：`OutPreClientSessionHandler.releaseToVelocity` 的 `<1.20.2` 分支恢复 `setActiveSessionHandler(StateRegistry.PLAY, VelocityInternalAccess.createInitialConnectSessionHandler(...))`（原被注释，旧 handler 残留）；`ForwardingModeSupportTest` 增加 legacy Handshake 的 skin textures property 覆盖；其余版本/转发路径复查通过。
- **不支持 forwarding mode=none（2026-12-29）**：`ForwardingModeSupport` 移除 NONE，`requireSupportedForwardingMode`/`validateForwardingConfiguration` 在启动时拒绝全局或 CTD 每服务器 `none`/未知值；NanoLimbo `applyForwardingOverride` 对 none 抛错；README/迁移说明同步。
- **客户端版本范围与转发模式适配（2026-12-28）**：`NettyLoginSessionHandler.handleServerLogin` 添加 `ProtocolVersion.isSupported` 闸门（Velocity 全支持 1.7.2～26.4.1）；新增 `util/ForwardingModeSupport.kt`（`ForwardingMode`、按枚举名解析 official/CTD 的 player-info-forwarding-mode、CTD per-server mode 反射探测、legacy/BungeeGuard Handshake 地址构造）；`OutPreBackendBridge` 按模式生成 Handshake serverAddress 并暴露 `forwardingMode()`；`OutPreBackendSessionHandler` 仅 MODERN 处理 `velocity:player_info`；`LoginProfilePacketReplacer` 在 legacy/bungee 模式下重写 Handshake 地址（档案替换后）、仅 MODERN 重写 LoginPluginResponse；NanoLimbo 按 Velocity forwarding mode 覆盖 `infoForwarding` 类型（含 BungeeGuard token）；插件 metadata authors 改 `SuyihQwQ`。
- **<1.20.2 无 UUID 客户端离线识别修复（2026-12-28）**：`ExtraUuidUtils.matchType` 对 null UUID 改为读取 `match.uuid-match.no-uuid`（`online` 默认 → `UNKNOWN`；`offline` → 新增 `OfflineUUIDType.NO_UUID`），不再受 `zero=true` 影响；`uuid-match.zero` 只匹配显式全 0 UUID；Host 前缀/代理 `isForceOfflineMode` 仍可判离线；修复 `PCL2UUIDUtil.adjustUUIDForSkin_Match` 00000 下溢；`auth-offline.toml` 示例/注释与 `OfflinePreLoginDetectionTest` 同步。
- **等待区认证服不注册进 server 列表（2026-12-27）**：`OutPreVServerAuth.init` 不再调用 `server.registerServer`；若 Velocity 已存在同名配置则复用，否则使用 `server.createRawRegisteredServer(ServerInfo(...))` 作为内部 `VelocityServerConnection` 的 `RegisteredServer`；`auth-label` 配置注释同步说明；`OutPreVServerAuthTest` 新增不注册/复用已有条目用例。
- **认证等待区上下文提示（2026-12-26）**：`PlayerAreaLifecycleListener` 新增 `WaitingAreaEntryHint`（`AUTH_PENDING`/`AUTH_TIMEOUT`/`AUTH_FAILED`/`VERIFIED_UNBOUND`/`VERIFIED`）与 `markWaitingAreaEntryHint`；`enter-waiting-area` 模板改为通用说明 + `<next-step>`，由 `waiting-area-next-*` 消息键按场景渲染；`BlockingInitialJoinSession` 认证超时回落标记 `AUTH_TIMEOUT`、失败/无 claim 标记 `AUTH_FAILED`（不覆盖已有更具体 hint）；`LoginManager.overVerifyInternal` 未绑定/档案冲突标记 `VERIFIED_UNBOUND`；`chat.only-allowed-commands` 去除无条件绑定引导。`MessageServiceTest` 覆盖各场景文案。
- **档案注册登录方式 / 分流 / 绑定广播（2026-12-26）**：`User` 新增 `registrationLoginMethod`/`registrationLoginMethodKey`，`UserTable` 新增 3 个 nullable 列（`SchemaUtils.createMissingTablesAndColumns` 自动补列）；`VelocityHyperZoneUserService.createUser` 写入凭证登录方式与 `BackendAttemptListOverrideRegistry.keyFor(method, channelId)`，`getUser` 对旧档案经 `ProfileRegistrationMethodResolverRegistry`（ygg 100/floodgate 80/offline 10）推断并回填；Floodgate 凭证新增 `loginMethodOverride`，GN 标记到达后对本次新建档案 `syncRegistrationLoginMethodFromSession` 回写；分流解析改用 `effectiveKeyFor`（档案注册键优先，历史档案回退当前登录键）；`ipjoin-broadcast` 仅在 `isBoundDifferentMethod` 时传档案注册方式，模板新增 `<bound-registration>` / `bound-registration` 消息键。测试：`BackendAttemptListOverrideTest` 6 例、`IpJoinBroadcastListenerTest` 新增绑定广播用例、`InGameProfileDatabaseTest` 新增注册方式持久化用例。
- **按后端隔离 Tab 的基岩版跨后端显示修复（2026-12-26）**：`profile-skin` 新增 `broadcast-scope`（默认 `same-server`，可选 `all`）；`ProfileSkinUpdateBroadcaster.broadcastSkinUpdate` 默认只向与目标同后端的已 attach 玩家发送 `UpsertPlayerInfo`/`LegacyPlayerListItem`；`isDeliveryComplete` 区分档案写入与投递，目标未连后端时 `ProfileSkinService` 保留 pending 并在进入游戏区/重试时补发。`ProfileSkinSubModule` 传入配置。
- **floodgate-gn 独立与后端尝试列表覆盖（2026-12-23）**：新增 `subplugin/floodgate-gn` 独立模块（`FloodgateGnSubModule` 通过 `api.net.clientChannelHandlers.register` 挂 `FloodgateGnClientHandler`；读取 `hzl:client-type` 与 `hzl:backend-route`；`EmbeddedModuleRegistry.floodgateGn`、`ModulesConfig.floodgateGn`、split `hzl-floodgate-gn`）；核心 `ClientTypeMarkerHandler` 删除，`FloodgateHyperZoneCredential.netease` 字段删除（auth-floodgate 仅保留 Floodgate 国际默认登录方式）。后端尝试列表覆盖分散在各登录方式配置：`auth-yggd/<entry>.toml` 的 `[backend-attempt-list]`（每个 Yggdrasil 入口独立）、`auth-floodgate.toml`（国际基岩版）、`floodgate-gn.toml`（网易基岩版）、`auth-offline.toml`（离线）均有 `enabled`/`servers`；`BackendAttemptListOverrideRegistry`（API）注册 provider，`BackendAttemptListOverride` 解析；`VelocityServerSelectionUtil` 用首个有效配置 server；`OutPreAuthSessionHandler.connectToReleasedTarget` 的 `connectToBackendAttempts` 使用该列表，显式 disabled 时跳过 `hzl:backend-route` 回退。测试：`FloodgateGnClientHandlerTest` 4 例、`BackendAttemptListOverrideTest` 4 例。
- **皮肤应用优化（2026-12-22）**：API 新增 `ProfileSkinReadinessRegistry`（按 `loginIdentity.uuid` 记录 `hzl:skin` RECEIVED/COMPLETED/FAILED）；`NetEaseSkinChannelHandler` 合法包 markReceived；`OutPreVServerAuth.decideSkinWait/runWhenFloodgateSkinReady`：Floodgate 2s、绑定 UUID 不同仅 500ms 宽限，网易未收到原始包 1.2s 宽限（persona/无皮肤不白等）、收到后等 MineSkin 最长 6s、FAILED 立即放行；`ProfileSkinUpdateBroadcaster.broadcastSkinUpdate` 返回 Boolean，`ProfileSkinService` 晚到/原始皮肤广播 pending + 500/1500/3000/5000ms 重试 + `GameAreaEnterEvent`/`PlayerFinishConfigurationEvent`/`UserAttachedEvent` 触发，成功后 markCompleted；`ProfileSkinSelfReplayService.replaySelf` 补本人回放；`MineSkinClient` 408/429/5xx/IOException 一次重试（Retry-After/rateLimit.delay，500–3000ms）。测试 27 例。
- **已知问题**：配置未注册热重载；离线渠道无上游皮肤来源；Floodgate 皮肤依赖 Floodgate 事件/`skin_uploaded` 属性与代理 UUID 匹配（默认 HZL 身份改写 UUID 时依赖兜底属性与晚到广播，未来新加入玩家可能仍见后端旧档案皮肤）；MineSkin 实际 API/限流待实机验证；README 多处过时；测试 6 类 27 例。

### 8.4 helper-chatsession（`subplugin/helper-chatsession/`）

- **用途**：在线模式客户端收到 login success 进入 PLAY 后立即发 serverbound `CHAT_SESSION_UPDATE`（sessionId UUID + ProfileKey{expiresAt, publicKey, signature}）；HZL 在登录阶段决定/改写客户端身份并转发给后端，该包透传可能引发后端问题。模块在后端连接 outbound pipeline 拦截并丢弃它（仅 `isOnlinePlayer` 且 `kill-chat-session=true`），limbo 登录服直接退役，离线玩家首包退役。
- **入口/配置**：`HelperChatSessionBootstrap`→`HelperChatSessionPlugin`→`HelperChatSessionSubModule`（内置 `modules.helperChatSession`，默认 true）；`helper-chatsession.toml`：`kill-chat-session`(true)、`debug`(false)、`auto-learn`(true)、`packet-ids`（协议号→包 id，默认表 `761→0x20, 762→0x06, 766→0x07, 768→0x08, 771→0x09, 775→0x0A`，floor lookup 无上界）。无 messages 资源、无命令、无 README。
- **匹配**：`ChatSessionUpdatePacketMatchers` = id 匹配（`ChatSessionPacketIdTable`）+ 结构匹配（UUID+expiry 2015–2100+VarInt key 32..4096+VarInt sig 32..4096，恰好消费完）；结构命中但 id 未命中且协议号高于已知最高 → 自学习并 5s 去抖落盘。`ChatSessionKillerLifetime`：armed=256 / unarmed=4096 累计放行包预算，超预算卸载 handler 并告警。
- **本轮修复**：`ChatSessionPacketIdTable.load()` 返回 `HZLConfig` 并注册到 `HZLConfigRegistry`，覆写 `reload()` 同步内存表；`/hzl reload` 调 `reloadAll()`；`/hzl config regenerate` 保留学习条目并同步快照；自学习/落盘加锁；匹配改为单次 `evaluate` 避免重复解析/重复学习。
- **已知问题**：结构匹配启发式仍可能误判；`isLimboLoginServer` 与核心重复实现；依赖 Velocity proxy 内部类与 outbound `ByteBuf` 假设；测试 6 例（含 reload/regenerate）。

### 8.5 backend-nanolimbo（`subplugin/backend-nanolimbo/`，内嵌 NanoLimbo 1.16.0）

- **定位**：outpre 模式内置等待区/认证服后端，替代已删除的 `backend-hzlimbo`。使用 vendored NanoLimbo 1.16.0 源码（`NanoLimbo/src/main/java` + `resources/dimension` NBT 资源），原生支持 **1.7～26.4**（含 1.13～1.20.1 与 26.4）；核心仅在 `vServer.mode=outpre` 且 `modules.backend-nanolimbo=true` 时内嵌加载。
- **入口/配置**：`NanoLimboPlugin`（split 插件 `hzl-backend-nanolimbo`）/ `NanoLimboSubModule`；数据目录 `plugins/hyperzonelogin/backend-nanolimbo/`，`settings.yml`（NanoLimbo YAML，默认 `bind 127.0.0.1:30066`、`infoForwarding.type=MODERN`、`secret='@forwarding.secret'`、`netty.transportType=NIO`，默认中文等待区标题/副标题/BossBar/动作栏/页眉页脚，`playerList.username=WaitingArea`；`joinMessage.enable=false`，避免与 HZL `enter-waiting-area` 重复）；模块启动时从 Velocity 内部 `VelocityConfiguration.getForwardingSecret()`（反射，回退读取工作目录 `forwarding.secret`）自动写 `backend-nanolimbo/forwarding.secret`。`/hzl-limbo restart` 重载 `settings.yml`；修改 `bind.port` 需同步 `core.toml` 的 `v-server.outpre.auth-port`。
- **内嵌实现**：`ua.nanit.limbo.server.HyperZoneLimboServer` 继承 vendored `LimboServer`（源码改为非 final）；跳过 NanoLimbo 控制台命令线程与 JVM shutdown hook，由模块生命周期管理；同步 bind 端口（占用时 start 抛错）、幂等 start/stop/restart、连接快照、`Log` 改为 slf4j（移除 logback 依赖）；`NanoLimboSubModule` 监听 `ProxyShutdownEvent` 停止，并注册 `/hzl-limbo` 管理命令。
- **命令/消息**：`/hzl-limbo status|start|stop|restart|connections`（别名 `/hzllimbo`，`hyperzonelogin.admin`）；生命周期操作单线程串行 + `busy` 互斥；命令消息走 `messages/backend-nanolimbo/{zh_cn,en_us}.toml`，无硬编码 fallback；连接列表受 `logPlayersIp` 控制脱敏。
- **兼容性**：`v-server.is-limbo-backend=true` 时 `LimboVServer` 识别 outpre auth 目标并让 `LoginProfilePacketReplacer` 退役；NanoLimbo 请求 Modern Forwarding 时由 `OutPreBackendSessionHandler` 应答，转发真实 IP/档案；`modules.backend-nanolimbo=false` 可关闭内嵌 limbo，改用外部 limbo 或真实等待服。
- **测试/验证**：`HyperZoneLimboServerTest` 3 例（启动/绑定/停止、restart 重载、内置默认 `settings.yml` 启动并校验文案/actionBar）；`vc-runtest` 实跑确认 `NanoLimbo 1.16.0` 在 `127.0.0.1:30066` 启动、模块加载成功、forwarding secret 自动写入。⚠️ 真实 1.13/1.16.5/1.20.1/1.21/26.x 客户端登录与 Yggdrasil 认证流程仍需实机验证；无 HZL `HZLConfig` 模型，不参与 `/hzl reload`。

### 8.6 compat-raknet（`subplugin/compat-raknet/`）

- **定位**：Raknetify2 客户端 pipeline 兼容模块；仅安装 `raknetify` 时由内置 `requiredPluginIds` 启用（split 插件 `CompatRaknetPlugin` 以 `PostOrder.LAST` 等待主插件并检查 `hyperzonelogin`/`raknetify`）。不改变 HZL 登录状态机，也不要求 Raknetify2 改动。
- **根因**：Raknetify2 在 `postInitServerChannel` 把 `raknetify-velocity-event-listener` 插到 `"handler"` 之前，且其 `channelRead` 需在 HZL 消费 `EncryptionResponsePacket` 前捕获共享密钥、在 `ENCRYPTION_ENABLED` 时安装 `MultiChannellingEncryption`。默认顺序 `h2l_login_handler → raknetify listener → handler` 会让 HZL 先消费加密响应，导致 Raknetify2 断言失败/连接异常，进而可能触发 Yggdrasil 协程的断线竞态。
- **实现**：`CompatRaknetSubModule.register` 调用 `api.net.clientChannelHandlers.deferLoginHandlerUntilActive()`；核心 `HZLServerChannelInitializer` 不再在初始化时直接插入 `h2l_login_handler`，而是先挂 `h2l_deferred_login_installer`，在 `channelActive`（或首个 `channelRead` 兜底）时再 `addBefore("handler", "h2l_login_handler", ...)`，从而自然排在 Raknetify2 监听器之后；TCP 连接行为不变。`RaknetPipelineCompatHandler` 仅做诊断：发现顺序错误时输出警告，调试模式记录正确顺序，不修改 pipeline（避免 Netty 非 `@Sharable` handler 无法 remove/re-add 的限制）。
- **配置/资源**：`compat-raknet.toml`：`enabled`(true)、`defer-login-handler`(true)、`debug`(false)；`enabled && defer-login-handler` 决定是否请求延迟插入，`/hzl reload` 通过覆写 `HZLConfig.reload()` 动态应用（仅影响新连接）；注册 `HZLConfigRegistry("compat-raknet")`；`config-comments/compat-raknet/{en_us,zh_cn}.toml`；无玩家消息/命令；内置 `modules.compat-raknet` 默认 true（split 插件亦检查核心开关）。
- **测试**：`RaknetPipelineCompatHandlerTest` 5 例 + `CompatRaknetSubModuleTest` 3 例（默认/关闭配置/热重载）；核心 `HZLServerChannelInitializerTest` 5 例（延迟/默认/idempotent/首包兜底/可关闭）。⚠️ 需在真实 Raknetify2 + Velocity 环境验证登录、加密、压缩、多通道与切服。

### 8.7 ipjoin-broadcast（`subplugin/ipjoin-broadcast/`）

- **定位**：把原独立插件 `/home/kyle/Development/ipjoin-broadcast` 的“进服 IP 归属地广播”内置为 HZL 独立模块（内置 monolith + split 插件 `hzl-ipjoin-broadcast` 双形态，均由 `core.toml` `modules.ipjoin-broadcast` 开关控制，默认开启）。
- **触发/广播**：监听 `GameAreaEnterEvent`（进入游戏区；不会在等待区/认证服触发）；只向已 attach 的游戏区玩家发送（避免向等待区/配置阶段玩家直接写聊天包）；按玩家 UUID 去重（断线清理，重连重新广播；归属地缓存可复用）。
- **查询/缓存**：固定 `https://uapis.cn/api/v1/network/ipinfo?ip={ip}`（3s 连接/读取超时）；独立 2 线程守护线程池异步执行；成功结果按 IP 缓存 `cache.ttl-seconds`（默认 86400，`0` 不缓存）；失败不缓存；`/hzl reload` 刷新配置并清空缓存。
- **归属地格式化**：`location.format` + `location.fields`（占位符 → JSON 路径，点号分隔）拼接，字段缺失/null 替换空串，折叠空白，结果为空视为失败；非 primitive 字段报错。
- **失败处理**：无 IP/查询异常/失败 → 后台 warning；广播中 `<ip>`/`<location>` 使用 `messages/ipjoin-broadcast` 的 `unknown` 本地化文本（`<player>`/`<ip>`/`<location>`/`<login-method>` 占位符）。
- **登录方式**：从 `GameAreaEnterEvent.hyperZonePlayer.loginMethod` 读取（凭证/运行时覆盖），缺失时按 `authChannelId` 保守回退（`offline`/`floodgate`）；`IpJoinBroadcastMessages.loginMethodLabel` 按接收者语言渲染 `login-method-*`：官方→“正版”、皮肤站→`detail`（入口 `name`）、Floodgate→国际/网易基岩版、离线→离线登录、空→未知；皮肤站 `detail` 为空时显示未知。
- **配置/资源**：`ipjoin-broadcast.toml`（`cache.ttl-seconds`/`location.format`/`location.fields`）；`messages/ipjoin-broadcast/{zh_cn,en_us}.toml`（MiniMessage 广播模板、`unknown` 与 `login-method-*`）；`config-comments/ipjoin-broadcast/{zh_cn,en_us}.toml`；注册 `HZLConfigRegistry("ipjoin-broadcast")`。
- **迁移差异**：原插件 `[messages].broadcast`（`&` 颜色码）改为 `messages/ipjoin-broadcast` 的 MiniMessage 模板；触发点由首次 `ServerConnectedEvent` 改为 `GameAreaEnterEvent`；只广播给游戏区玩家；删除原独立插件 jar 避免重复广播。
- **测试**：`IpJoinLocationServiceTest` 9 例 + `HttpIpJoinLocationFetcherTest` 6 例 + `IpJoinBroadcastListenerTest` 7 例 + `IpJoinBroadcastSubModuleTest` 3 例 = 25 例（含登录方式标签/回退与注释翻译覆盖）。⚠️ `GameAreaEnterEvent` 为提示性事件（不保证严格唯一/完整）；模块会向第三方 `uapis.cn` 发送玩家 IP；Geyser/Floodgate 场景下 `Player.getRemoteAddress()` 取决于转发配置。

## 9. 配置、消息与数据目录

### 9.1 数据目录布局（`plugins/hyperzonelogin/`）

| 路径 | 说明 |
|---|---|
| `start.toml` | `language`(zh_cn)、`ready`(false，必须 true 才启动)；不受 i18n 影响 |
| `core.toml` | `CoreConfig`：`database`/`remap`/`misc`（空）/`debug`/`modules`/`vServer`/`messages` |
| `messages/{en_us,zh_cn}.toml`、`messages/<ns>/*.toml` | 核心/模块消息（模块注册时复制，不覆盖已有） |
| `config-comments/{en_us,zh_cn}.toml`、`config-comments/<ns>/*` | 配置注释翻译 |
| `auth-offline.toml`、`auth-yggd.toml`、`auth-yggd/*.toml`、`auth-floodgate.toml`、`safe.toml`、`profile-skin.toml`、`helper-chatsession.toml`、`compat-raknet.toml`、`ipjoin-broadcast.toml` | 各模块 TOML 配置（均在数据目录根，除 `auth-yggd/*.toml`、`data-merge/`） |
| `backend-nanolimbo/{settings.yml,forwarding.secret}` | 内嵌 NanoLimbo 的 YAML 配置与自动同步的 Velocity forwarding secret |
| `data-merge/{multilogin.toml,authme.toml,merge-ml.log,merge-am.log}` | data-merge 配置/日志 |
| `libs/`、`data/hyperzone_login.db` | 运行库缓存（bStats 重定位在 `libs/relocated/group-org.bstats/`）、默认 SQLite |

> 所有配置文件、消息与注释翻译资源均为 **TOML**。旧版 `.conf`（HOCON）文件在首次读取时自动迁移为同名 `.toml` 并备份为 `.conf.bak`；迁移失败时保留旧文件并告警。`config-comments` 的平铺翻译键在 TOML 中以引号键（如 `"config.safe.ip-limit.max" = "..."`）保存。

### 9.2 `core.toml` 主要键

| 键 | 默认 | 说明 |
|---|---|---|
| `database.type` | `SQLITE` | `SQLITE`/`MYSQL`/`MARIADB`/`POSTGRESQL`；`H2` 抛错；其他回退 SQLite |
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
| `v-server.is-limbo-backend` | `true` | 登录服是否内置 limbo（真实等待服/外部认证服必须 false） |
| `v-server.backend.fallback-auth-server` | `lobby` | backend 等待服名 |
| `v-server.backend.{enable-player-info-compensation,enable-profile-compensation,enable-name-hot-change,enable-uuid-hot-change}` | true,true,true,false | backend 兼容/补偿开关 |
| `v-server.outpre.{auth-label,auth-host,auth-port}` | `outpre-auth`,`127.0.0.1`,30066 | 认证服逻辑名/直连地址（`init()` 自动注册虚拟 server） |
| `v-server.outpre.{presented-host,presented-port,presented-player-ip}` | `""`,-1,`""` | 桥接暴露连接信息（`presented-player-ip` 经 `resolveForwardedPlayerIp` 生效） |
| `v-server.outpre.struck-online-mode` | `true` | 在线玩家走阻塞认证（struck） |
| `messages.{default-locale,fallback-locale,use-client-locale}` | `zh_cn`,`en_us`,true | i18n |
| `binding-code.expire-minutes` | `0` | 绑定码有效期（分钟）；`<= 0` 永不过期 |

✅ 注释覆盖：核心与各模块的 `@Comment` 键均已在 `config-comments/<ns>/{zh_cn,en_us}.toml` 中提供中英翻译（含新增 `ipjoin-broadcast`）；`v-server.backend`/`v-server.outpre` 表头注释已补齐。⚠️ 部分 README 仍有其他旧描述（详见 `AGENT.DETAIL.md` §13.3）。

### 9.3 配置系统与消息系统

- `ConfigLoader.loadConfig<T>`（api）：**TOML** + Configurate ObjectMapper（Kotlin data class）。`TomlNodeCodec`（`api/util/TomlNodeCodec.kt`）基于 `tomlj` 2.2.0 完成 TOML ↔ `CommentedConfigurationNode` 转换并保留 `#` 注释、表结构与带点号的引号键；`ConfigLoader` 负责文件头、注释翻译（`ConfigCommentTranslatorProvider`）、schema 比对告警与旧版 `.conf`（HOCON）自动迁移（写入同名 `.toml`，旧文件重命名为 `.conf.bak`，失败保留旧文件并告警）；首次/虚拟节点写入默认值与注释；`HZLConfig.set/regenerate` 保持 TOML 注释与格式；反序列化失败回退默认对象。`@Comment("config.xxx")` 的值是**注释翻译 key**，不是 TOML 路径。
- `HZLConfig<T>`（api/config）：构造时把默认对象序列化并遍历注释得到 `Comment id → keyPath`；`open fun reload()` 允许模块覆写同步运行时快照；`get/set/contains/reload/regenerate`；`HZLConfigRegistry` 按名称注册（`core`、`safe`、`auth-offline`、`auth-yggd`、`auth-floodgate`、`helper-chatsession`、`compat-raknet`、`ipjoin-broadcast` 等；`backend-nanolimbo` 的 `settings.yml` 为独立 YAML，不注册）；`/hzl reload` 调 `reloadAll()`，`/hzl config regenerate` → `regenerateAll()`（保留旧值、补默认、删多余键）。`profile-skin` 未注册；`data-merge` 每次迁移重读。
- `MessageService`：`load` 创建 `messages/`、复制内置 `en_us`/`zh_cn`（不覆盖已有）、扫描 `messages/**/*.toml` 按 locale 合并；渲染 locale 链：客户端 locale（`use-client-locale` 时读取；**`hasSentPlayerSettings()` 为 false 时不读取 Velocity 默认 `en_us` 设置，直接回退 `defaultLocale`**）→ `defaultLocale` → `fallbackLocale` → `en_us`；MiniMessage 模板 + `HyperZoneMessagePlaceholder`（`text`/`component`）；缺失 key 每个 `${locale}:${key}` 只 warn 一次并返回 `<red>Missing message:</red> <white>key</white>`。无硬编码 fallback（AGENT.MD §8.1.1）。模块 helper 用 `HyperZoneMessageServiceProvider.get()`；`HyperZoneModuleMessageResources.copyBundledLocales(dataDir, ns, classLoader, locales=[en_us, zh_cn])` 复制 messages/config-comments 并 reload。
- 全仓资源仅 `en_us`/`zh_cn`（维护者已移除 ru；AGENT.MD §8.1 按双 locale 执行）；floodgate/backend-nanolimbo/safe 等已按 `CommandSource?` 渲染玩家 locale，auth-offline 仍有少量按名渲染入口需实机核对。

## 10. 命令与权限速查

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
| `/login`(`l`) `/register`(`reg`，2 参数) `/changepassword`(`cpass`/`changepass`) `/logout` `/unregister`(`delaccount`) `/email`(`mail`) `/totp`(`2fa`) | auth-offline | 玩家 | 见 §7.1 |
| `/hzl-merge ml|am` | data-merge | `hyperzonelogin.admin` | 迁移 MultiLogin / AuthMe 数据 |
| `/hzl-limbo [status|start|stop|restart|connections]`（`/hzllimbo`） | backend-nanolimbo | `hyperzonelogin.admin` | 管理内嵌 NanoLimbo 等待区 |
| `/codecgen` | paper | `hzl.codecgen`（op） | 导出 registry codec/tags |

## 11. 关键文件地图

- **根**：`AGENT.MD`、`memory.md`、`README*.md`、`THIRD_PARTY_NOTICES.md`、`build.gradle.kts`、`settings.gradle.kts`、`gradle.properties`、`gradle/libs.versions.toml`、`HEADER.txt`、`.github/workflows/*`。
- **api**：`HyperZoneApi.kt`、`event/**`、`db/{User,InGameProfile,InGameProfileCandidate,table/*,HyperZoneDatabaseManager}.kt`、`player/*`、`profile/*`、`config/*`、`util/*`、`message/*`、`module/HyperSubModule.kt`、`net/*`、`vServer/HyperZoneVServer.kt`、`command/*`、`log/*`、`dependency/*`。
- **velocity**：`HyperZoneLoginBootstrap.java`、`HyperZoneLoginMain.kt`、`manager/*`、`player/*`、`listener/*`、`command/*`、`profile/*`、`inject/network/*`、`vServer/outpre/*`、`vServer/backend/*`、`vServer/limbo/*`、`vServer/command/*`、`database/*`、`reflect/*`、`util/*`、`message/*`、`config/*`、`module/EmbeddedModuleRegistry.kt`、`metrics/*`、`dependency/RelocatingDependencyPathProcessor.java`、`src/official|ctd/kotlin`、`resources/{messages,config-comments,velocity-plugin.json}`。
- **subplugin**：各模块入口 `*Bootstrap.java`/`*Plugin.kt`/`*SubModule.kt`；业务/配置/表/监听器见 §7/§8；资源 `messages/<ns>/*`、`config-comments/<ns>/*`、`velocity-plugin.json`。
- **tooling**：`cli/src/**`、`paper/src/**`、`vc-runtest/src/**`、`buildSrc/src/main/kotlin/icu/h2l/gradle/*`。

## 12. 开发指南（常见任务）

- **改登录流程/放行**：读 §4 与 AGENT.MD §1-§6；改 `LoginManager`、`OutPreVServerAuth`+`outpre/session/*`、`BackendAuthHoldListener`、`UnAttachedPlayerListener`；保持“认证通过+attach”门槛与 `loginSuccessIdentity` 一致性；区域事件不得当强逻辑。
- **新增认证模块**：见 §7.4 checklist；遵守 Credential/User/IGP 边界、i18n 无 fallback、失败提示下一步、`UnsupportedOperationException`。
- **新增功能模块**：实现 `HyperSubModule`；消息用 `HyperZoneMessageServiceProvider.get()`；网络包用 `api.net.backendChannelHandlers`；DB 用 `api.databaseManager` + 模块自己的表；内置需在 `EmbeddedModuleRegistry` 加 spec + `ModulesConfig` 加开关 + `registerConfiguredEmbeddedModules` 调用。
- **新增事件**：放 `api/event/<domain>/`；需等待用 `@AwaitingEvent`；核心触发点 `fire(...).join()`/`then...`；在 §4.9 登记。
- **新增配置**：对应 `@ConfigSerializable` 类加字段 + `@Comment("config.xxx")`；在 `config-comments/<ns>/{zh_cn,en_us}.toml` 补翻译；配置文件统一为 TOML（`ConfigLoader` 自动生成带注释的表结构）；需跨模块/热重载则注册 `HZLConfig` 到 `HZLConfigRegistry` 并让读取处取最新值；注意 `reloadRuntimeConfigs` 只重载 core/messages。
- **新增消息**：`MessageKeys` 加 key（核心）或模块 helper；所有内置 locale 同步加；用 `render/send`；禁止硬编码 fallback。
- **新增 DB 表/字段**：核心表 `api/db/table`，模块表放模块 `api/db`（或模块 `db` 包，现 profile-skin 如此）；helper 只单表 CRUD；跨表编排在 service；旧库迁移放 `velocity/database/migration`；建表用 `SchemaUtils.createMissingTablesAndColumns` 或 `TableSchemaManager`；注意前缀。
- **改 `/rename`**：按 AGENT.MD §3 应先补 `LoginRenameEvent` 与等待区流程重试，或明确以现有实现为准并修重复判断/预检 UUID 不一致/失败回滚；同时处理 yggd（缺 `withRegistrationName`）与 floodgate（阻塞无凭证）不可用问题。
- **改 `/bindcode` / `/unbind`**：业务在 `UserBindingCodeService`/`UserUnbindService`；`BindingCodeStore` + `BindingCodeDatabaseHelper`；`/unbind` 边界不可突破；加过期需在 service 显式判 `created_at`。
- **改等待区/vServer**：实现 `HyperZoneVServerAdapter`；接入 `HyperZoneLoginMain` 适配器选择；注意 `needsBackend*Compat` 标志、`getRegisteredVServer`/`isPlayerInWaitingArea` 契约与 `UnAttachedPlayerListener`。
- **改皮肤**：`ProfileSkinService`（预处理/缓存/修复/注入）、`ProfileSkinSelfReplayService`（必须用 `loginSuccessIdentity`）、`ProfileSkinConfig`、两张表；支持更多认证渠道需扩展 `ProfileAuthenticatedEvent` 触发点；切 MineSkin v2 需同步端点/请求体/解析/README。
- **改 limbo 协议**：`ProtocolVersions.kt`、`PlayPackets.kt`、`ConfigPackets.kt`、`RegistryCodec.kt`/`MinimalRegistryTable.kt`、`dimension/*.snbt`（用 `paper` 导出）并实机验证。
- **改构建/依赖**：`build.gradle.kts`、`gradle/libs.versions.toml`、模块 `build.gradle.kts`、`buildSrc`、`HyperZoneLoginBootstrap`；CTD 构建必须独立 JVM。
- **调试**：`core.toml` `debug.log.*`、`debug.slow-test.enabled`；模块 `debug` 开关；`/hzl uuid`、`/hzl-limbo status`。

## 13. 已知偏差、坑与待验证项

> 2026-12-16 在完全权限环境下完成一轮风险修复；全量 `./gradlew test` 通过（2m5s），`spotlessCheck` 通过。以下为修复后的真实状态。

### 13.1 规范 vs 实现（AGENT.MD 重点差异）

1. ✅ `/rename`：已按 AGENT.MD §3 重构；等待区/未 attach/待建档上下文/`getCreateBlockedReason` 校验；只改会话 `registrationName` + `withRegistrationName` + `replaceCredential` + fire `LoginRenameEvent`；失败回滚；成功后仅 `triggerVServerReJoinForPlayer(source)` 重试本人；不创建 User、不写绑定、不 attach。
2. ✅ `HyperZoneCredential`：AGENT.MD 已同步为 `withRegistrationName(new): HyperZoneCredential`（默认抛 `UnsupportedOperationException`，不再用 null 静默表示不支持）；offline/yggd/floodgate 均已实现。
3. ✅ 三语资源：按维护者决定（`0b8767e` 移除俄语）仅保留 `en_us`/`zh_cn`；AGENT.MD §8.1 按双 locale 执行（§13.1 旧“三语”差异不再适用）。
4. ✅ i18n 兜底：`UserBindingCodeService`、`LoginVerifyListener`、`MergeMessages.failed`、`SafeMessages`、`NanoLimboMessages`、backend/outpre 失败提示等已改为消息 key；`MergeMessages`/`NanoLimboMessages`/`SafeMessages` 补齐双 locale 键覆盖测试。
5. ✅ 单一职责/upsert：`FloodgateAuthRepository` 拆显式 create/update；`EntryDatabaseHelper` 不再同 pid 改 name；`MergeUserWriter` 拆 `findProfileIdByUuid`/`findProfileIdByNameLower`；profile-skin 拆单表 repository + `ProfileSkinBindingService`；yggd 准备阶段只读、`commitPreparedAuth` 提交点显式写库。
6. ⚠️ profile-skin 表已迁至 `profile-skin/api/db`；`data-merge` 独立部署在 `merge/api/db` 镜像 auth 模块表结构（改表需同步）。

### 13.2 已修复风险（本轮，均有单测/编译验证；标注待实机的除外）

- **选择性合并上游 26.4 兼容（2026-12-21，上游 `6bbe677`）**：更新 Velocity/CTD 4.4.1、Netty 4.2.22.Final、Brigadier 固定版本、Paper 26.4 dev bundle；`NettyLoginSessionHandler` 接入 26.4 X25519 + HKDF 密钥交换、`ApplyOptions`/`OptionsApplied` 延迟加密；`OutPreAuthSessionHandler` 延迟压缩（`LoginAcknowledged` 后启用）与 `ServerLoginSuccessPacket.options`；`CodecDumpPlugin` 增加 26.4 codecKey/包 id 导出；补齐 `@HZL-COMPAT[26.4]` 标记与 AGENT.MD §14 升级清单；保留本 fork 的 `ServerLoginSuccessPacketReplacer` 身份记录、`OutPreAuthSessionHandler` Cookie 处理、`HZLServerChannelInitializer` Raknetify2 延迟挂载、`NettyLoginSessionHandler` 公钥校验 return 修复；跳过上游 `backend-hzlimbo` 协议/资源改动与 `58d080b`（本 fork 已用内嵌 NanoLimbo 1.16.0，原生支持 26.4）；补充 CTD 兼容仓库 `repo.velocityctd.com/releases`，CTD 单测排除未发布的 `velocity-permission-integration-spi` 运行期依赖；CTD 变体单测通过。

- **等待区重派发/语言/Floodgate 冲突（2026-12-20）**：`AuthListener`/`FloodgateVServerAuthListener` 用 `attemptedChannels` 跳过阻塞回落等待区后的自动重派发（`onAuthServerJoined`），避免重复提示与“Yggdrasil 已通过又报所有入口失败”；`/rename`、`/hzl re` 显式重试不受影响。`MessageService` 未收到 ClientSettings 前回退服务端默认语言，修复登录阶段 `auth-succeeded`/`profile-skin`/`verified-unbound` 等英文提示。Floodgate 建档冲突提交未绑定凭证并保留会话，`/rename`/`/bindcode use` 可用（`complete` 读取 `registrationName`）。`/rename` 区分无凭证（`rename.no-credentials`）与多/冲突凭证；`/bindcode use` 无凭证提示补充 Floodgate 说明；Floodgate `binding-conflict` 不再建议无效的 `/bindcode`。
- **绑定码绑定后身份一致性 / 旁观穿墙（2026-12-20）**：等待区 `/bindcode use` 绑定已有档案后活动 IGP 可能不同于客户端已收到的 `loginSuccessIdentity`，造成客户端/后端实体 UUID 不一致（tab 同名双条目、旁观无法穿墙）。新增 `ResolveLoginSuccessIdentityEvent`（API）与 `OfflineLoginIdentityResolveListener`（auth-offline：仅离线连接，按登录名查 `offline_auth` → 活动 IGP）；新增 `LoginSuccessIdentityHintRegistry`（重连前记录原登录 UUID→目标 IGP 的 5 分钟提示，桥接 success 前优先采用；`OfflineAuthService.resolveLoginTargetEntry` 当前名未注册时回退 `loginSuccessIdentity.name`，覆盖离线 `/rename` 重连）；`BridgeWaitingAreaJoinSession.onLoginActivated` 在 `sendLoginSuccess` 前解析身份（已 attach 用活动 IGP，否则事件预解析，未解析回退 `loginIdentity`）；`OutPreVServerAuth.hasLoginSuccessIdentityMismatch/shouldReconnectForIdentityMismatch/reconnectForIdentityMismatch` 在 `finishVerifiedFlow` 拦截不一致并提示 `player.identity-changed-reconnect` 后断开重连（15s 防循环；在线仅 struck 模式重连，离线重连后由预解析对齐）；新增 API `PlayerGameModeTracker` + 核心 `ClientGameModeTrackerHandler`（客户端出站观察 `JoinGamePacket`/`RespawnPacket`/`UpsertPlayerInfoPacket` 的 gameMode），`ProfileSkinSelfReplayService`（配置完成 replay 延迟 100ms）与 `ProfileSkinUpdateBroadcaster` 写入真实 gameMode，修复 ADD_PLAYER 默认 0 覆盖旁观模式；在线 `/bindcode use` 合并（`mergeAttachedUser`）后会话保持合并前当前 IGP（`bindActiveInGameProfile`），避免缓存切到目标活动 IGP 造成代理/后端不一致；核心消息新增 `player.identity-changed-reconnect`（双 locale + 迁移包同步）；测试 +13：`ClientGameModeTrackerHandlerTest` 3、`OutPreIdentityMismatchTest` 4、`OfflineLoginIdentityResolveListenerTest` 3、`LoginSuccessIdentityHintRegistryTest` 3（broadcaster 测试补 gameMode 断言）。
- **ipjoin-broadcast（内置独立插件）**：新增 `subplugin/ipjoin-broadcast` 独立模块（monolith 内嵌 + split 插件 `hzl-ipjoin-broadcast`）；监听 `GameAreaEnterEvent`（不曾在等待区触发），异步查询 uapis.cn（3s 超时、失败/无 IP 本地化“未知”）、IP 缓存（默认 86400s、`0` 关闭、`/hzl reload` 清空）、`location.format` + `location.fields` JSON 路径格式化；只广播给已 attach 的游戏区玩家，按 UUID 去重（断连清理）；消息/注释/配置注册、`/hzl reload` 与 `modules.ipjoin-broadcast` 开关齐备；随后新增登录方式展示（`login-method-*` 消息、`<login-method>` 占位符、Yggdrasil 官方/皮肤站名、Floodgate 国际/网易基岩版、离线），tests 25 例。
- **登录方式与 GN 协作**：API 新增 `HyperZoneLoginMethod`/`HyperZoneLoginMethodKind`，`HyperZoneCredential.loginMethod` 与 `HyperZonePlayer.loginMethod`/`updateLoginMethod`；Yggdrasil 凭证按入口算官方/皮肤站名，Floodgate 默认国际基岩版，离线固定离线登录；核心 `ClientTypeMarkerHandler` 在客户端 pipeline（登录处理器之前）观察 `hzl:client-type`（`netease`/`international`）并更新玩家覆盖；GN 扩展新增 `ClientTypeMarkerTranslator` 包装 `JavaLoginFinishedTranslator`，网易会话在 CONFIGURATION 阶段发 `hzl:client-type=netease`，并重建 `dist/GeyserNeteaseExtension.jar`（2026-12-22 同步 GN 1.15.1：3,669,046 字节，SHA256 `30d79922…`；适配 Geyser 2.12.2 / 网易 3.10 / 协议 898，配置 v2，移除 ZLog 与旧协议 codec；1.15.1 增加 persona 皮肤跳过 `hzl:skin`、锻造台/鞘翅等修复；HZL 的 `hzl:client-type` 与 `hzl:skin` 协作接口不变）；新增 `ClientTypeMarkerHandlerTest` 3 例、`VelocityHyperZonePlayerTest` 登录方式 1 例、`YggdrasilCredentialServiceTest` 登录方式 1 例、ipjoin 登录方式测试 3 例。
- **基岩版皮肤方案 A+B**：Floodgate API 升 `2.2.5-SNAPSHOT`（补 opencollab releases 仓库）；`ProfilePropertiesApplySupport` 合并代理玩家已有属性；`FloodgateSkinListener` 订阅 `SkinApplyEvent` + `skin_uploaded` 兜底、写代理 textures 并 fire `ProfileAuthenticatedEvent(entryId=floodgate)`；outpre 放行前 `runWhenFloodgateSkinReady` 最多等 2s；`profile-skin` 将 `floodgate` 按受信任上游签名纹理处理（默认 trusted entries 加 floodgate，代码始终信任），新增 `ProfileSkinUpdateBroadcaster` + `ProfileSkinPlayerInfoPackets` 广播晚到皮肤；新增 `ProfilePropertiesApplySupportTest` 3 例、`FloodgateSkinListenerTest` 5 例、`ProfileSkinUpdateBroadcasterTest` 3 例、`ProfileSkinServiceLateFloodgateTest` 2 例。
- **Floodgate**：`acceptInitialProfile` 确保登录期 `HyperZonePlayer`（`create(channel,name,uuid,true)`），失败移除 session 并返回 `Failed`；`complete` 显式处理既有 XUID 绑定冲突（`bindingConflict`，不再静默 merge）；`/rename`/`/bindcode use` 可用（建档冲突时可绑定）；配置注册 `HZLConfigRegistry`；消息按 `CommandSource?` 渲染。
- **Raknetify2 兼容（compat-raknet）**：新增模块与客户端 handler 注册 API；`compat-raknet.toml` 支持 `enabled`/`defer-login-handler`/`debug` 并支持 `/hzl reload` 动态切换（仅影响新连接）；`deferLoginHandlerUntilActive(enabled)` 将 `h2l_login_handler` 延迟到 `channelActive`，保证 Raknetify2 监听器先收到 `EncryptionResponsePacket` 并在 `ENCRYPTION_ENABLED` 时安装多通道加密；诊断处理器不改 pipeline；核心/模块单测覆盖。⚠️ 真实 Raknetify2 环境待复测。
- **Yggdrasil**：首批失败可回退全量批次（`first-batch-fallback`）；`VServerJoinEvent` 重注册等待区上下文；`LoginHandleRequest` 无缓存/无进行中任务时重试（`/hzl re`、`/rename` 后可恢复）；`total-timeout` 默认 10s 低于 dispatch 12s；entry `timeout/retry/retry-delay` 已读取；协程异常兜底为 `AuthTaskFailed`；准备阶段只读，提交点 `commitPreparedAuth` 显式建 User/写 entry；`withRegistrationName` 支持；`EntryBindingStore` 拆读写；`HyperZonePlayerAccessor.getByChannelOrNull` 可空查询 + 断线取消不缓存 + 离线清理/claim 终止，修复 `未找到对应的 HyperZonePlayer` 协程崩溃。
- **auth-offline**：host 匹配修正；null UUID 仅 `zero=true` 才判离线；`/logout` 清理会话并 `resetVerify`/断线；`resolveEntryByPlayer` 对待绑定凭证不再按名称回退；pending registration 支持 `/rename`；配置热重载（`HZLConfigRegistry` + 指纹）；邮箱发送器可重载；消息/注释补齐。
- **backend**：`BackendRuntimeProfileCompensator.isRegisteredInProxy` 修正为 UUID/名称任一命中；`BackendAuthHoldListener` 失败提示 i18n（`unknown-reason`/`component` 占位符）；`onDisable` 关闭 DB/执行器。
- **outpre**：`/hzl re` 在等待区可重新 dispatch；阻塞认证失败回落等待区后会再次 dispatch（`shouldPublishAuthStartAfterJoin=true`）；`presented-player-ip` 用于转发 IP；bridge/replacer forwarding 版本解析统一到 `ForwardingSupport`（兼容 1 字节与 VarInt）；`LoginProfilePacketReplacer`/`ServerLoginSuccessPacketReplacer` 异常时仍转发原包并退役；`ServerboundCookieResponsePacket` 处理 `CookieReceiveEvent` 结果；网络注入安装后补装既有 endpoint（幂等）；`/hzl uuid` 补齐占位符。
- **profile-skin**：`skin_cache` 拆单表 CRUD + 绑定服务；孤儿缓存启动清理与替换/解绑清理（可复用来源缓存按保留期淘汰）；`insert` 失败不再绑定假 skinId；未签名纹理不落正式缓存（仅会话内 fallback）；MineSkin 默认 V2 并支持 V2/LEGACY_V1 请求/响应与 URL→UPLOAD 重试；`onApply` 只读内存缓存（attach 阶段后台预取）；self replay 使用 `loginSuccessIdentity`。
- **safe**：限流/冷却状态加锁并周期清理 + 容量上限；并发槽位按 channel 幂等预约/释放；`BypassGuardListener` 兜底 Floodgate/在线模式；仅 `INVALID_CREDENTIALS`/`TOTP_INVALID` 计入 IP 冷却；配置热重载；消息双 locale。
- **同 IP 并发限制修复（2026-12-16）**：`IpConcurrentOnlineGuard` 支持传入 `Channel` 自动监听 `closeFuture` 释放、计数前 prune 已关闭连接、同 channel/channelId 重复预约幂等、IPv6 归一化；`PreLoginGuardListener`/`BypassGuardListener` 使用 `asLongText()` 并传入 channel，`BypassGuardListener` 补 closeFuture 清理与断线容错；修复空服/低于上限仍报 `ip-concurrent-limit` 的槽位残留与误判。
- **data-merge**：AM 离线 UUID 与 auth-offline 一致（`Locale.ROOT` 小写）；ML entry 按 UUID 匹配（不按 name 覆盖）；whitelist 导出 `merge-ml-whitelist.txt` 并汇总；`/hzl-merge` 异步 + busy 互斥 + 失败原因 i18n；目标表结构本地镜像（独立部署不依赖 auth 模块类）；补齐 sqlite/mysql/h2 驱动；`SchemaUtils.create` 替代弃用 API；配置每次迁移重读。
- **helper-chatsession**：`/hzl reload` 通过 `HZLConfigRegistry.reloadAll()` + 覆写 `HZLConfig.reload()` 刷新内存表；`/hzl config regenerate` 保留学习条目并同步快照；自学习/落盘加锁；匹配改为单次 `evaluate`，避免重复解析与重复学习副作用；保留 256/4096 兜底退役。
- **backend-nanolimbo（内嵌 NanoLimbo）**：删除旧 `backend-hzlimbo`；vendored NanoLimbo 1.16.0 源码（1.7～26.4），`LimboServer` 非 final、`Log` 改 slf4j 无 logback；`HyperZoneLimboServer` 幂等生命周期/绑定/连接快照；`NanoLimboSubModule` 自动写 Velocity forwarding secret、启动内嵌 limbo、注册 `/hzl-limbo`、监听 shutdown；核心仅 outpre + `modules.backend-nanolimbo=true` 时加载，split 插件互斥；`vc-runtest` 实跑验证启动；新增内嵌服务器单测 2 例。
- **核心**：`onDisable` 停止 claim 执行器并断开数据库；`fireTableSchemaCreateAll()` 在模块注册后触发 `TableSchemaEvent.CREATE_ALL`；`VServerAuthStartEvent` 在 `LoginManager.dispatch` 前触发；`LoginHandleResult.userUUIDHint` 在 `overVerifyInternal` 消费（校验存在/一致）；slow-test 下外部 `overVerify` 返回 `BLOCKED_BY_SLOW_TEST`，`/over` 走 `overVerifyBySlowTestCommand`；`BindingCodeConfig.expireMinutes` 过期逻辑；`/hzl reload` 刷新全部注册配置；`NettyLoginSessionHandler` 无效 playerKey 补 `return`；`LoginManager` 断线清理 ready/conflict 状态；`createUserWithInitialIdentity` 回滚 IGP + User；`/hzl uuid`/`user use` 占位符补齐；`VelocityHyperZonePlayer.registrationName` 字段落地。

### 13.3 README/文档过时清单

- `velocity/README.md`：`ProfileTable`/`registerModule` 单参/`TableSchemaEvent` 统一建表/`auth-yggd`+`profile-skin` 自加载运行库/Kotlin 运行库清单等旧描述；`/hzl` 命令列表不全。
- `profile-skin/README.md`：`enabled`、`misc.enableReplaceGameProfile`、`ToBackendPacketReplacer`、`HyperZonePlayerProfileAttachedEvent`、`ServerLoginSuccessEvent` 监听、`clientOriginalUUID`、`skin_profile.profile_id`、auth-yggd 直接抛 `ProfileSkinPreprocessEvent`、旧 MineSkin 端点等均过时。
- `data-merge/README.md`：源名（MultiLogin 非 MinecraftLink）、`/hzl-merge` 细节（现已异步、whitelist 导出、表结构本地镜像）过时；错误文案仍写旧键名。
- `auth-offline/README.md`：`/register` 参数个数、`/logout` 语义、`/rename` 恢复路径等过时。
- `auth-yggd/README.md`：自加载运行库等描述过时；新增 `first-batch-fallback`/`total-timeout` 未记录。
- `auth-floodgate/README.md`：`VServerAuthStartEvent` 提交凭证、自行创建登录期玩家、静默 merge 等过时。
- `vc-runtest/README.md`：`VcRuntestBootstrap`、`collectSplitPluginJars`、`bundleDir`、split 复制均过时。
- `cli/README.md`：根 `paper-*.jar`、输出 jar 名、`./gradlew cli:build` 可执行假设、`--velocity-version` 示例偏旧。
- 根 README 未列 `cli`/`paper`/`vc-runtest`/`backend-nanolimbo`/`helper-chatsession`；Issue/PR 模板仍用 `openvc` 与旧 jar 名。

### 13.4 测试现状与未验证点

- **同步上游 PR #60/#62（2026-12-22 晚）**：应用 PR #60 outpre 配置切换：`OutPreClientSessionHandler` 写 StartConfiguration 后立即切出站 `MinecraftEncoder` 到 CONFIG 并安装配置切换队列（官方 `addPlayPacketQueueOutboundHandler` / CTD `addReconfigurationPlayPacketQueueHandler`，经 `VelocityConfigSwitchCompatibilityProvider`），修复 CONFIG 阶段 PLAY 包泄漏（#57）；应用 PR #62：`VelocityLoginCompatibilityProvider` 统一运行时探测（删除 official/ctd 分套 provider，`HyperZoneLoginMain` 启动 `verify`），`MessageService.regenerateBundledLocales`（TOML 版）并在 `/hzl config regenerate` 计数，补 `VelocityLoginCompatibilityProviderTest` 8 例、`OutPreClientReleaseToVelocityTest` 4 例、MessageService 1 例；全量 385 tests。
- **皮肤应用优化后（2026-12-22）**：`bash ./gradlew test spotlessCheck --console=plain` → **BUILD SUCCESSFUL**（372 tests / 0 failed / 0 skipped）；新增 `ProfileSkinReadinessRegistryTest` 2、`OutPreSkinWaitTest` 5、`ProfileSkinUpdateBroadcasterTest` +1、`ProfileSkinServiceNetEaseRawTest` +2、`MineSkinRetryPolicyTest` +2。
- **上游 26.4 合并后**：`bash ./gradlew test spotlessCheck --console=plain` → **BUILD SUCCESSFUL**（359 tests / 0 failed / 0 skipped；Velocity 4.4.1 首次解析/编译约 12m）；`bash ./gradlew :velocity:test -PvelocityCtd=true` → **BUILD SUCCESSFUL**（CTD 4.4.1-SNAPSHOT，121 tests）。Paper 26.4 模块编译与真实 26.4 客户端登录链路待实机验证。
- **本轮执行**：`bash ./gradlew test spotlessCheck --console=plain` → **BUILD SUCCESSFUL**（372 tests / 0 failed / 0 skipped；全量耗时约 2m53s）。分模块：velocity 126、api 19、auth-offline 33、auth-floodgate 28、auth-yggd 18、profile-skin 27、helper-chatsession 48、safe 29、data-merge 8、backend-nanolimbo 3、compat-raknet 8、ipjoin-broadcast 25、paper 0、vc-runtest 0。
- **本轮新增/变更**：删除 `backend-hzlimbo` 5 类 25 例；新增 `backend-nanolimbo` 内嵌服务器 2 例（启动/停止、restart）；修复 auth-yggd `EntryConfigManager` schema 检查误报并新增 1 例；`vc-runtest` 实跑确认内嵌 NanoLimbo 1.16.0 在 127.0.0.1:30066 启动；后续修复 `bindcode use` 提示“当前没有可绑定的认证凭证”：`LoginManager.runClaims` 保留未绑定凭证并支持同渠道重派发替换，新增 `LoginManagerTest` 2 例；随后优化等待区提示（核心/离线/Yggdrasil/Floodgate 文案 + 内嵌 NanoLimbo 中文展示），新增 `MessageServiceTest` 等待区文案与 MiniMessage 渲染 2 例与 `HyperZoneLimboServerTest` 内置默认配置启动 1 例；之后移除 Yggdrasil 多入口首批失败玩家提示与失败原因中的英文技术细节（`YggdrasilAuthenticator` 回调签名同步精简），新增 `YggdrasilMessageResourcesTest` 3 例；随后修复“Yggdrasil 已通过仍提示验证失败/重复提示/英文提示”与 Floodgate 建档冲突无凭证：新增 `AuthListenerTest` 重复派发跳过 1 例（`AuthListenerTest` 其余 3 例保留）、`MessageServiceTest` 未收到 ClientSettings 语言回退 1 例、`FloodgateAuthServiceTest` 建档冲突待绑定凭证与改名 2 例、`RenameCommandTest` 无凭证提示 1 例；随后新增 `ipjoin-broadcast` 模块 23 例（配置生成/注释翻译/热重载、归属地格式化与缓存、HTTP 获取器本地服务、监听广播/去重/失败/无 IP/非法配置）；本轮再新增登录方式/GN 标记/Floodgate 皮肤相关 20 例（`ClientTypeMarkerHandlerTest` 3、`VelocityHyperZonePlayerTest` +1、`YggdrasilCredentialServiceTest` +1、`FloodgateSkinListenerTest` 5、`ProfilePropertiesApplySupportTest` 3、`ProfileSkinUpdateBroadcasterTest` 3、`ProfileSkinServiceLateFloodgateTest` 2、ipjoin 登录方式 +2），全量 336 例通过。随后修复 `/bindcode use` 绑定后 tab 同名双条目与旁观无法穿墙：新增 `ResolveLoginSuccessIdentityEvent`/`OfflineLoginIdentityResolveListener`、outpre 身份不一致重连、`PlayerGameModeTracker`/`ClientGameModeTrackerHandler` 与皮肤包真实 gameMode，测试 +10（`ClientGameModeTrackerHandlerTest` 3、`OutPreIdentityMismatchTest` 4、`OfflineLoginIdentityResolveListenerTest` 3），全量 346 例通过；补充 `LoginSuccessIdentityHintRegistry`（3 例）、离线登录名回退与在线合并会话身份保持，全量 349 例通过；随后检查 `/unbind`：修复 Floodgate 自动绑定/Yggdrasil 联动组自动绑定导致解绑后重连被挂回原档案（`FloodgateAutoBindGuard`/`YggdrasilUnbindGuard` 30 分钟抑制），`UserUnbindService` 先校验代理在线再删绑定、离线解绑使用 `unbind.disconnected-offline` 文案、成功解绑清理身份提示；测试 +10（`FloodgateAutoBindGuardTest` 2、`FloodgateAuthServiceTest` +2、`YggdrasilUnbindGuardTest` 2、`YggdrasilCredentialServiceTest` +2、`UserUnbindServiceTest` +2），全量 359 例通过。
- **主要未覆盖/未验证**：真实 Velocity/CTD 内部反射与协议时序（outpre 桥接/阻塞、1.20.2-26.x、CONFIG/PLAY 切换、`/rename` 后各认证模块重试）、Floodgate 真实注入顺序与 API 行为、MultiLogin/AuthMe 真实 schema、SQLite/MySQL/MariaDB 方言差异、MineSkin 实际 API、Paper codec 导出、CTD 独立构建、`OutPreBackendBridge` <1.20.2 状态、内嵌 NanoLimbo 真实 1.13～26.4 客户端登录/Modern Forwarding/Yggdrasil 认证链路、Raknetify2 真实客户端登录/加密/压缩/多通道/切服。
- **仍需关注**：`DatabaseManager.dropTables()` 无调用；`CredentialChannelRegistry` 核心仍不校验注册；`getActiveInGameProfile` 读中写；`runClaims` 已移出 event loop 但默认单线程 executor 同步执行 DB I/O；`profile-skin` 配置未注册热重载；`data-merge` 无 dry-run；`backend-nanolimbo` 真实客户端握手/转发需实机验证；`helper-chatsession` 结构启发式误判可能；`auth-offline` 邮箱恢复连接名不一致等边界待实机复核。

## 14. 参考与维护

- 强制规范：[AGENT.MD](AGENT.MD)；用户文档：<https://docs.h2l.icu>；仓库 README：[README.md](README.md)、[README.zh-CN.md](README.zh-CN.md)
- 逐模块考古草稿（本地）：`.agentcache/memory/{10-core-flow,11-core-net-vserver-db,20-api,30-auth-offline,31-auth-yggd-floodgate,32-safe-data-merge-chatsession,33-profile-skin-hzlimbo,40-tooling-build}.md`
- 更新本文件时：同步检查 §1 模块表、§4 登录链路/事件表、§5 表结构、§7/§8 模块要点、§9 配置、§10 命令、§13 坑清单；新的“规范 vs 实现”差异记录到 §13.1 并提示用户。
