# AI Agent 开发与协作规范 (agent.md)

## 1. 项目定位与技术栈
- **项目名称**: `RootToolbox`（包名 `com.N.toolbox`）
- **目标平台**: Android 17 (`targetSdk = 37`, `compileSdk = 36`, `minSdk = 28`)，开启全局预见返回（`enableOnBackInvokedCallback="true"`）。
- **UI 风格**: 原生 Android 17 Settings Material 3 DayNight（`MaterialCardView` 22dp 圆角、`MaterialAlertDialogBuilder` 28dp 圆角、`MaterialSwitch`、可编辑 `ExposedDropdownMenu`）。
- **构建工具**: Gradle 8.11.1 + AGP 8.9.0 + Kotlin 2.1.0 + JDK 17，单 `:app` 模块，严禁引入重型第三方框架。

## 2. 界面文本与模块化规范
- **文本精简规范**：界面与菜单的全部文本必须足够精简，禁止冗长的解释性说明与多余括号提示。
- **模块分类与互相调用**：功能模块按职责合理划分（`ToolboxKit`、`AppManagerHelper`、`SchedulerEngine`、`ToolboxMonitorService`、`PerfStatsHolder`），必要时允许并鼓励跨模块直接互相调用，禁止重复造轮子。

## 3. 权限与核心工具约束
- **权限层级**: `ROOT (3) > SHIZUKU (2) > ADB (1) > NONE (0)`。
- **ADB 自动自我授取**：调用 `WRITE_SECURE_SETTINGS` 等受保护权限失败时，优先通过 `ToolboxKit.ensureWriteSecureSettings` 自动自我授权并重试，仅在仍失败时提示用户手动授予。
- **APatch / KernelSU / Magisk 兼容**: 探测 Root 管理器二进制必须使用 `command -v apd ksud magisk 2>/dev/null || true`；每次刷新权限前重置失效的 `su` 句柄。
- **菜单分级**: 菜单项不显示“最低需求”文本；权限不足时直接置灰（`alpha = 0.45f`）并禁用点击。

## 4. 功能与安全约束
- **网络服务器**: 禁止使用非自由或中国大陆默认服务器（小米 NTP/网络检测可选源除外）；网络检测服务器仅允许可返回 HTTP 204 的真实检测端点，禁止将纯 DNS 服务列入。
- **性能与曲线**: 实时帧率优先通过 `service call SurfaceFlinger 1013` 帧计数差值采样；充放电页面同时绘制功率/时间与温度/时间同轴曲线。
- **CI 与签名**: Workflow 仅在 `workflow_dispatch` 与 `release` 时触发，通过 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`、`RELEASE_TOKEN` 完成固定密钥签名与 Release 自动上传。
