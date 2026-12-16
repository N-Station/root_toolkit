# RootToolbox

面向 Android 17（`targetSdk = 37` / `compileSdk = 36`）的轻量级、原生 Material 3 DayNight 风格系统工具箱，采用单 `:app` 模块架构，零臃肿依赖、极速冷启动。

## 核心功能

- **独立授权中心（`AuthActivity`）**：支持 **Root**（Magisk / KernelSU / APatch）、**Shizuku**（Binder/UserService）、**ADB**（一键复制/执行 `pm grant` 与 `appops` 命令）三级权限自适应与热刷新。
- **全局开关与静音监控（`GlobalSettingsFragment` + `ToolboxMonitorService`）**：
  - 启动即开启 `IMPORTANCE_LOW` 静音通知，实时显示当前电池温度（℃）与充放电功率（`W`，负值 `-` 表示放电）。
  - **性能浮窗显示定制**：独立开关控制 CPU 频率、GPU 频率、FPS、充放电功率的浮窗显示。
  - **VPN 自动开关私人 DNS**：VPN 连接前自动读取并保存系统原 `private_dns_mode` 与 `private_dns_specifier`，断开后自动恢复。
- **App 管理（`AppManagerFragment`）**：
  - 优先按最高可用权限（`ROOT` → `SHIZUKU/ADB UID 2000` → `PackageManager` API）读取应用列表。
  - 冻结默认使用 `pm disable-user --user 0`（隐藏桌面图标），支持解冻、暂停、APK/APKS 提取。
  - 支持卸载应用；当 `/system` 为只读（RO）且常规卸载不可用时，自动生成 Systemless 覆盖移除模块（`.replace`）并支持 Root 一键刷入。
- **网络检测服务器设置（`NetworkToolsFragment`）**：
  - 采用可编辑下拉菜单，默认使用全球可访问的非中国大陆自由/无日志服务器（Cloudflare、Pool NTP、Google、V2EX、Quad9），并保留可选小米源。
- **系统调度（`SchedulerFragment`）**：
  - 自动扫描并联动第三方调度模块（`uperf`、`uperfgt`、`/data/powercfg.sh`、`fas-rs` 等），支持省电/均衡/性能/极速四档切换与 **手动模式**（按 CPU 集群与 GPU 节点设置频率与调速器）。
- **帧率记录与充放电曲线（`PerfMonitorFragment` + `PerfOverlayService`）**：
  - 默认浮窗为紧凑 FPS 胶囊，点击即可开始/停止录帧，自动绘制帧率曲线与充放电功率曲线，并支持导出 CSV 到 `Download/RootToolbox/`。

## 权限矩阵与菜单分级

功能菜单不再展示“最低需求”文本，当当前权限不足时自动置灰并禁用点击：
- **无需特权**：全局开关与性能浮窗、App 列表读取与提取、帧率/充放电曲线查看
- **ADB（UID 2000 / `WRITE_SECURE_SETTINGS`）**：网络检测服务器设置、VPN 自动开关私人 DNS、自我授权悬浮窗/UsageStats
- **Root**：系统调度模块联动与手动定频、Systemless 模块刷入、强制卸载系统应用
