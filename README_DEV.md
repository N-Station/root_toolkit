# RootToolbox 开发与 CI 编译说明

## 1. GitHub Actions 自动编译
仓库已内置 `.github/workflows/build.yml`：
- 推送至 `main`/`master` 或手动触发 `workflow_dispatch`，自动使用 JDK 17 + Android SDK 37 + Gradle 8.11.1 编译 `Debug` 与 `Release (Unsigned)` APK，并在 Actions Artifacts 中提供下载。

## 2. 已内置模块清单
1. **App 管理 (`features/appmanager`)**：软件列表、冻结/停用、Split APK 提取、自动生成 Systemless 模块 ZIP（含 `arm64` 原生库与 `privapp-permissions` 白名单）及 Root 一键刷入。
2. **NTP 与去感叹号 (`features/network`)**：NTP 服务器配置与 Captive Portal 网络检测服务器切换/关闭。
3. **系统调度 (`features/scheduler`)**：CPU 各核频率/调速器查看与省电/均衡/性能一键切换。
4. **浮窗性能面板 & 帧率记录 (`features/perf`)**：可拖拽性能浮窗（FPS/CPU/温度/功耗）与帧率 CSV 录制（统计 Avg / 1% Low / Min / Max）。
5. **VPN 自动开关私人 DNS (`features/vpndns`)**：前台服务监听 `TRANSPORT_VPN`，连接时自动关闭 `private_dns_mode`，断开时自动恢复预设。

## 3. 扩展新功能
在 `features/<模块>/` 下新建 `Fragment`，使用 `PrivilegeManager.exec(...)` 执行命令，并在 `core/ToolMenuRegistry.kt` 追加一条 `ToolMenuItem` 即可。
