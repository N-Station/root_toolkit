# AI Agent 开发与协作规范 (agent.md)

## 1. 项目定位与技术栈
- **项目名称**: `RootToolbox`（包名 `com.toolbox.root`）
- **目标平台**: Android 17 (`targetSdk = 37`, `compileSdk = 36`, `minSdk = 26`)
- **UI 风格**: 原生 Android 17 Settings Material 3 DayNight（`MaterialCardView` 22dp 圆角、`MaterialAlertDialogBuilder` 28dp 圆角、`MaterialSwitch`、可编辑 `ExposedDropdownMenu`）。
- **构建工具**: Gradle 8.11.1 + AGP 8.9.0 + Kotlin 2.1.0 + JDK 17，单 `:app` 模块，严禁引入重型第三方框架。

## 2. 权限与核心工具约束
- **权限层级**: `ROOT (3) > SHIZUKU (2) > ADB (1) > NONE (0)`。
- **APatch / KernelSU / Magisk 兼容**:
  - 探测 Root 管理器二进制时严禁使用 `which a b c`（任意一个不存在会返回非 0 退出码），必须使用 `command -v apd ksud magisk 2>/dev/null || true`。
  - 每次刷新权限前重置失效的 `su` 进程句柄，确保在 Shizuku 已授权时后开启 APatch Root 仍能正确升级为 `ROOT`。
- **全局函数复用 (`ToolboxKit`)**:
  - 所有 Shell 命令、自我权限授予（`appops` / `pm grant`）、前台应用监听、sysfs 读写、电池温功耗读取必须优先调用 `ToolboxKit` 中的全局封装函数，禁止在 Fragment/Service 中重复造轮子。
- **菜单分级**:
  - 菜单项不显示“最低需求”文本；权限不足时直接置灰（`alpha = 0.45f`）并禁用点击。

## 3. 功能与安全约束
- **网络服务器**: 禁止使用非自由或中国大陆默认服务器（小米 NTP/网络检测可选源除外）。默认预设使用 Cloudflare / Pool NTP / Google / V2EX / Quad9。
- **App 管理**: 优先使用最高权限（`pm list packages -f -u`）读取列表；冻结使用 `pm disable-user --user 0` 隐藏图标；系统应用卸载失败时生成 `.replace` Systemless 覆盖模块。
- **VPN 私人 DNS 联动**: 位于全局子菜单（`GlobalSettingsFragment`），VPN 连接时必须先读取并保存系统原 `private_dns_mode` 和 `private_dns_specifier`，断开后按原状态恢复。
- **CI 验证要求**: 每次修改后必须推送至 `main` 分支并通过 GitHub Actions 验证 `RootToolbox-debug` 与 `RootToolbox-release-unsigned` 两个 APK 产物构建成功。
