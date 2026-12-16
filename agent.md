# AI Agent 开发与协作规范 (agent.md)

## 1. 项目定位与技术栈
- **项目名称**: `RootToolbox`（包名 `com.toolbox.root`）
- **目标平台**: Android 17 (`targetSdk = 37`, `compileSdk = 36`, `minSdk = 26`)
- **UI 风格**: 原生 Android 17 Settings Material 3 DayNight（`MaterialCardView` 22dp 圆角、`MaterialAlertDialogBuilder` 28dp 圆角、`MaterialSwitch`、可编辑 `ExposedDropdownMenu`）。
- **构建工具**: Gradle 8.11.1 + AGP 8.9.0 + Kotlin 2.1.0 + JDK 17，单 `:app` 模块，严禁引入重型第三方框架。

## 2. 界面文本与模块化规范
- **文本精简规范**：界面与菜单的全部文本必须足够精简，禁止冗长的解释性说明与多余括号提示（例如禁止出现“自动检测系统模块”“负值表示放电”等啰嗦提示语）。
- **模块分类与互相调用**：功能模块按职责合理划分（`ToolboxKit`、`AppManagerHelper`、`SchedulerEngine`、`ToolboxMonitorService`、`PerfStatsHolder`），必要时允许并鼓励跨模块直接互相调用（如 `SchedulerFragment` 直接调用 `AppManagerHelper.loadApps` 选择应用、`ToolboxMonitorService` 直接调用 `SchedulerEngine` 与 `ToolboxKit`），禁止重复造轮子。

## 3. 权限与核心工具约束
- **权限层级**: `ROOT (3) > SHIZUKU (2) > ADB (1) > NONE (0)`。
- **APatch / KernelSU / Magisk 兼容**:
  - 探测 Root 管理器二进制时严禁使用 `which a b c`，必须使用 `command -v apd ksud magisk 2>/dev/null || true`。
  - 每次刷新权限前重置失效的 `su` 进程句柄，确保在 Shizuku 已授权时后开启 APatch Root 仍能正确升级为 `ROOT`。
- **全局函数复用 (`ToolboxKit`)**:
  - Shell 命令、自我授权（`appops` / `pm grant`）、系统设置读写（`readGlobalSetting` / `readSystemSetting` / `readSecureSetting` / `put*Setting`）、前台应用监听（`observeForegroundApp`）、sysfs 读写、电池温功耗读取必须调用 `ToolboxKit`。
- **菜单分级**:
  - 菜单项不显示“最低需求”文本；权限不足时直接置灰（`alpha = 0.45f`）并禁用点击。

## 4. 功能与安全约束
- **网络服务器**: 禁止使用非自由或中国大陆默认服务器（小米 NTP/网络检测可选源除外）；网络检测服务器仅允许可返回 HTTP 204 的真实检测端点，禁止将纯 DNS 服务（如 `dns.quad9.net`）列入网络检测服务器列表。
- **App 管理**: 优先使用最高权限（`pm list packages -f -u`）读取列表；冻结使用 `pm disable-user --user 0` 隐藏图标；系统应用卸载失败时生成 `.replace` Systemless 覆盖模块。
- **VPN 私人 DNS 联动**: 点击开启开关时立即读取并记录系统当前 `private_dns_mode` 与 `private_dns_specifier`；VPN 连接后关闭，VPN 断开后按记录写回。
- **系统调度**: 未检测到第三方调度模块时默认不开启内置调度；开启后支持配置各模式频率限制及分应用规则（调度模式、自动关闭自动亮度、自动开启 GPS）。
- **CI 验证要求**: 每次修改后必须推送至 `main` 分支并通过 GitHub Actions 验证 `RootToolbox-debug` 与 `RootToolbox-release-unsigned` 两个 APK 产物构建成功。
