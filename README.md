# HyperZoneLogin

**HyperZoneLogin** is a Velocity-based authentication framework for Minecraft proxy networks.
It is designed for servers that need to support multiple login flows under one unified profile system.

**Languages:** [English](README.md) | [简体中文](README.zh-CN.md)

**Fork maintainer:** [SuyihQwQ](https://github.com/SuyihQwQ)
**Client / proxy compatibility:** Supports every Minecraft protocol version supported by Velocity 4.4.1 — from 1.7.2 through 26.4.1. `player-info-forwarding-mode` may be `modern`, `legacy` or `bungeeguard` (`none` is not supported and is rejected at startup); `modern` is recommended when all backend servers are Minecraft 1.13+, while `legacy` / `bungeeguard` are for networks that must use servers below 1.13. Velocity-CTD per-server forwarding modes are respected.
**Database:** SQLite (default), MySQL, MariaDB and PostgreSQL are supported for the core database.


> **Recommended to use with [SuyihQwQ/GeyserNetease](https://github.com/SuyihQwQ/GeyserNetease).**
> This HyperZoneLogin fork is built to pair with that GeyserNetease fork for Minecraft China (NetEase) Bedrock clients: it provides NetEase 3.10 / Bedrock 1.21.130 (protocol 898) support, the `hzl:client-type` marker and the `hzl:skin` NetEase skin bridge used by `auth-floodgate` and `profile-skin`.

[![GitHub Release](https://img.shields.io/github/v/release/HyperZoneLogin/HyperzoneLogin?label=Release)](https://github.com/HyperZoneLogin/HyperzoneLogin/releases)
[![License](https://img.shields.io/github/license/HyperZoneLogin/HyperzoneLogin?label=License)](./LICENSE)
[![Discord](https://img.shields.io/discord/1492467475810484244.svg?logo=discord&label=Discord)](https://discord.gg/dCAeNyR9TA)
[![QQ Group](https://img.shields.io/badge/QQ%20Group-832210691-12B7F5?logo=tencentqq&logoColor=white)](https://qm.qq.com/q/GZWVfEyokS)
[![Proxy Stats](https://img.shields.io/bstats/servers/30691?logo=minecraft&label=Servers)](https://bstats.org/plugin/velocity/HyperZoneLogin/30691)
[![Proxy Stats](https://img.shields.io/bstats/players/30691?logo=minecraft&label=Players)](https://bstats.org/plugin/velocity/HyperZoneLogin/30691)

## What it does

HyperZoneLogin helps you build a consistent authentication layer for a Velocity network.

- Supports multiple authentication methods in one project
- Keeps players in a controlled auth / waiting flow until authentication is complete
- Unifies profile creation, profile binding, and post-auth routing
- Can be extended with optional modules for security, migration, and skin handling

## Supported authentication methods

HyperZoneLogin currently provides these authentication modules:

| Method | Module | Summary |
|---|---|---|
| Local / Offline accounts | `auth-offline` | Register, log in, change password, unregister, email recovery, optional short sessions, and optional TOTP 2FA |
| Yggdrasil authentication | `auth-yggd` | Authenticate with Mojang-style or compatible Yggdrasil services, including configurable multiple entries |
| MC Unified Pass authentication | `auth-nide8` | Nide8Auth (MC统一通行证) as a separate module that depends on auth-yggd verification and runs after built-in Yggdrasil entries |
| Floodgate / Bedrock authentication | `auth-floodgate` | Recognize Floodgate players, treat Bedrock access as a trusted authentication channel, bridge Floodgate skins into the profile pipeline, and distinguish NetEase Bedrock via the [SuyihQwQ/GeyserNetease](https://github.com/SuyihQwQ/GeyserNetease) marker |

In other words, the project is suitable for networks that need one or more of the following:

- classic offline/local account login
- Yggdrasil-based premium or custom online authentication
- Bedrock player access through Floodgate / Geyser setups

## Optional modules

Besides authentication, the repository also includes several supporting modules:

| Module | Purpose |
|---|---|
| `safe` | Entry-layer protection such as rate limiting, abnormal name checks, and temporary cooldowns |
| `data-merge` | Migration tools for importing data from older systems such as MinecraftLink / legacy ML and AuthMe |
| `profile-skin` | Skin extraction, repair, caching, and profile skin application for authenticated profiles (including Floodgate/Bedrock textures) |
| `ipjoin-broadcast` | Looks up a player's IP location on game-area entry and broadcasts it with the login method to game-area players (embedded from the former standalone plugin) |
| `floodgate-gn` | Floodgate GeyserNetease (NetEase Bedrock) collaboration: hzl:client-type login method marker and hzl:backend-route backend attempt list |

## Documentation

If you are new to the project, start here:

- **User documentation:** <https://docs.h2l.icu>
- **Chinese README:** [`README.zh-CN.md`](README.zh-CN.md)

For module-specific details, see the READMEs inside:

- [`velocity`](./velocity/README.md)
- [`auth-offline`](./subplugin/auth-offline/README.md)
- [`auth-yggd`](./subplugin/auth-yggd/README.md)
- [`auth-nide8`](./subplugin/auth-nide8/README.md)
- [`auth-floodgate`](./subplugin/auth-floodgate/README.md)
- [`safe`](./subplugin/safe/README.md)
- [`data-merge`](./subplugin/data-merge/README.md)
- [`profile-skin`](./subplugin/profile-skin/README.md)
- [`ipjoin-broadcast`](./subplugin/ipjoin-broadcast/README.md)
- [`floodgate-gn`](./subplugin/floodgate-gn/README.md)
- [`backend-companion`](./backend-companion/README.md) — optional Bukkit backend plugin for late skin sync

## Community

- GitHub Issues: <https://github.com/HyperZoneLogin/HyperzoneLogin/issues>
- Discord: <https://discord.gg/dCAeNyR9TA>
- QQ Group: <https://qm.qq.com/q/GZWVfEyokS>

## Support the project

If HyperZoneLogin helps your network, you can support development and maintenance here:

[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support%20Project-FF5E5B?logo=kofi&logoColor=white)](https://ko-fi.com/ksqeib)
[![爱发电](https://img.shields.io/badge/%E7%88%B1%E5%8F%91%E7%94%B5-%E6%94%AF%E6%8C%81%E9%A1%B9%E7%9B%AE-946CE6)](https://afdian.com/a/ksqeib445)

If you do not want to sponsor, you can still help by:

- reporting bugs and feedback through Issues
- improving documentation
- submitting high-quality pull requests
- recommending the project to other server owners
