# AI Agent 开发与协作规范 (agent.md)

## 1. 项目定位与技术栈
- **项目名称**: `RootToolkit`（包名 `com.N.toolbox`）
- **目标平台**: Android 17 (`targetSdk = 37`, `compileSdk = 36`, `minSdk = 28`)，开启全局预见返回（`enableOnBackInvokedCallback="true"`）。
- **UI 风格**: 原生 Android 17 Settings Material 3 DayNight（`MaterialCardView` 22dp 圆角、`MaterialAlertDialogBuilder` 28dp 圆角、`MaterialSwitch`、可编辑 `ExposedDropdownMenu`）。
- **构建工具**: Gradle 8.11.1 + AGP 8.9.0 + Kotlin 2.1.0 + JDK 17，单 `:app` 模块，严禁引入重型第三方框架。

## 2. 界面文本与模块化规范
- **文本精简规范**：界面与菜单的全部文本必须足够精简，禁止冗长的解释性说明与多余括号提示；全中文交互。
- **模块分类与全局复用**：功能模块按职责合理划分（`ToolboxKit`、`AppManagerHelper`、`SchedulerEngine`、`ToolboxMonitorService`、`PerfStatsHolder`），通用能力（如应用选择与搜索过滤 `ToolboxKit.setupAppSelector` / `ToolboxKit.showAppPickerDialog`）统一抽出至全局复用，禁止在多个页面重复造轮子。
- **跨进程数据同步**：`:main` 与 `:bg` 独立进程间的配置变更（如分应用调度规则）必须通过包内广播或服务 `Intent` 显式传递最新数据并立即落盘（`.commit()`）同步内存缓存，严禁跨进程直接依赖 `SharedPreferences` 的进程内缓存。
- **统一错误日志**：所有功能异常统一调用 `ToolboxKit.logFeatureError(featureName, rawError)` 输出原始报错至日志页。

## 3. 权限与核心工具约束
- **权限层级**: `ROOT (3) > SHIZUKU (2) > ADB (1) > NONE (0)`。
- **ADB 自动自我授取**：调用 `WRITE_SECURE_SETTINGS` 等受保护权限失败时，优先通过 `ToolboxKit.ensureWriteSecureSettings` 自动自我授权并重试，仅在仍失败时提示用户手动授予。
- **APatch / KernelSU / Magisk 兼容**: 探测 Root 管理器二进制必须使用 `command -v apd ksud magisk 2>/dev/null || true`；每次刷新权限前重置失效的 `su` 句柄。
- **菜单分级**: 菜单项不显示“最低需求”文本；权限不足时直接置灰（`alpha = 0.45f`）并禁用点击。

## 4. 功能与安全约束
- **网络服务器**: 禁止使用非自由或中国大陆默认服务器（小米 NTP/网络检测可选源除外）；网络检测服务器仅允许可返回 HTTP 204 的真实检测端点，禁止将纯 DNS 服务列入。
- **性能与曲线**: 性能浮窗优先读取 SurfaceFlinger 刷新率/帧率并兼容 `DisplayManager` 回退；充放电页面同时绘制功率/时间与温度/时间同轴曲线。
- **CI 与签名**: Workflow 仅在 `workflow_dispatch` 与 `release`（`types: [published]`）时触发，避免同时监听 `published` 与 `created` 导致重复构建；通过 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`、`RELEASE_TOKEN` 完成固定密钥签名与 Release 自动上传。

## 5. Git 分支与发布规范
- **先 dev 后 main**：新功能开发与问题修复必须先在 `dev` 分支完成开发并验证测试通过后，再合并至 `main` 分支；禁止跳过 `dev` 直接在 `main` 上开发。
- **按需发布 Tag / Release**：仅在明确需要发版时迭代版本号、推送 Tag 并发布 GitHub Release；常规代码修复或未要求发版时只推送分支代码，不推新 Tag。
- **CI 触发控制**：Push 代码后无需轮询等待 CI 结果。
