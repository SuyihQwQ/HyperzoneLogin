# Floodgate GeyserNetease (floodgate-gn)

从 `auth-floodgate` 中独立出来的 GeyserNetease（GN）协作模块。

- 监听客户端 `hzl:client-type`（`netease` → 网易基岩版 / `international` → 国际基岩版登录方式）
- 监听客户端 `hzl:backend-route`（按行的 Velocity 后端尝试列表）
- 无 GN 扩展时静默不生效；不依赖任何 GN 类
- 开关：`core.toml` → `modules.floodgate-gn = true`（默认开启）
