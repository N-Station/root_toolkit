# AI Agent 开发与协作规范 (agent.md)

## 1. 项目定位与技术栈
- **项目名称**: `RootToolkit`（包名 `com.N.toolkit`）
- **目标平台**: Android 17 (`targetSdk = 37`, `compileSdk = 36`, `minSdk = 29`)，开启全局预见返回（`enableOnBackInvokedCallback="true"`）。
- **UI 风格**: 原生 Android 17 Settings Material 3 Expressive（`MaterialCardView` 24dp 圆角、无边框色阶容器、`Md3BottomSheet`、`MaterialSwitch`、统一的 `Widget.RootToolkit.TextInputLayout` + 右侧下拉图标选择器）。
- **构建工具**: Gradle 8.11.1 + AGP 8.9.0 + Kotlin 2.1.0 + JDK 17，单 `:app` 模块，启用 R8 资源压缩（保留 `-dontobfuscate` 不混淆），严禁引入重型第三方框架。

## 2. 界面文本与全局复用规范（严禁重复造轮子）
- **文本精简规范**：界面与菜单的全部文本必须足够精简，禁止冗长说明、多余括号提示和“与”字；全中文交互。
- **交互统一**：所有预制选项（DNS、NTP、204、SIM 国家码等）统一使用 `Widget.RootToolkit.TextInputLayout` + `ic_chevron_down` + `Md3BottomSheet.showOptionPicker`，禁止在不同页面各写一套下拉弹窗。
- **触感反馈**：统一调用 `SpringMotion.haptic(v)`，直接跟随系统触感反馈设置，不单独提供开关。
- **已经抽取的全局公共能力（直接复用，不必重复造轮子）**：
  - `AppIconLoader`（`core/AppIconLoader.kt`）：统一应用图标解析（含禁用态 / APK 归档回退）与共享内存缓存 `ConcurrentHashMap`。
  - `ToolboxKit`（`core/ToolboxKit.kt`）：特权 Shell、系统设置读写、权限自我授予、电池快照、深度休眠统计、`setupAppSelector`（支持搜索 + 下拉刷新 + 缓存瞬时渲染）、`showAppPickerDialog`。
  - `AppManagerHelper.cachedApps`：全局应用列表内存缓存，`loadApps(context, forceRefresh = false)` 默认走缓存，下拉刷新传 `forceRefresh = true`。
  - `IceBoxHelper.cachedApps` / `applyPushedEnabledState`：冰箱列表内存缓存；Hook 推送冻结/解冻状态后直接更新本地缓存，不回查 `PackageManager`，全量刷新仅用于首次无缓存或手动下拉刷新。
  - `Md3BottomSheet`（`ui/Md3BottomSheet.kt`）：统一底部弹窗（`showActionSheet`、`showOptionPicker`、`showInfoListSheet`）。
  - `SpringMotion`（`ui/SpringMotion.kt`）：弹性物理动效与系统触感统一收口。
  - `XposedConfigProvider` / `XposedConfigReader`：零磁盘文件 Xposed IPC 通信，严禁向 `/data/system/` 写入配置文件。
- **跨进程数据同步**：`:main` 与 `:bg` 独立进程间的配置变更必须通过包内广播或服务 `Intent` 显式传递最新数据并立即落盘（`.commit()`）同步内存缓存。
- **统一错误日志**：所有功能异常统一调用 `ToolboxKit.logFeatureError(featureName, rawError)` 输出原始报错至日志页。

## 3. 权限与核心工具约束
- **权限层级**: `ROOT (3) > SHIZUKU (2) > ADB (1) > NONE (0)`。
- **ADB 自动自我授取**：调用 `WRITE_SECURE_SETTINGS` 等受保护权限失败时，优先通过 `ToolboxKit.ensureWriteSecureSettings` 自动自我授权并重试。
- **APatch / KernelSU / Magisk 兼容**: 探测 Root 管理器二进制必须使用 `command -v apd ksud magisk 2>/dev/null || true`；每次刷新权限前重置失效的 `su` 句柄。
- **菜单分级**: 菜单项不显示“最低需求”文本；权限不足时直接置灰（`alpha = 0.45f`）并禁用点击。

## 4. 功能与安全约束
- **网络服务器**: 项目内禁止内置任何非自由网络或中国大陆服务器（包括示例与占位提示）；DNS 预制仅使用 Cloudflare / Quad9 / AdGuard / Mullvad / NextDNS / Google 等来源；204 端点仅允许真实返回 HTTP 204 的检测地址。
- **性能与帧率**: 性能浮窗统一使用 `dumpsys SurfaceFlinger --timestats` 单一数据源，采样窗口 1000ms，直接取整显示（不保留小数）；充放电页面同时绘制功率/时间与温度/时间同轴曲线。
- **CI 与签名**: Workflow 仅在 `workflow_dispatch` 与 `release`（`types: [published]`）时触发；通过 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`、`RELEASE_TOKEN` 完成固定密钥签名与 Release 自动上传。

## 5. Git 分支与发布规范
- **先 dev 后 main**：新功能开发与问题修复必须先在 `dev` 分支完成开发并验证后再合并至 `main`；禁止跳过 `dev` 直接在 `main` 上开发。
- **按需发布 Tag / Release**：仅在明确需要发版时迭代版本号、推送 Tag 并发布 GitHub Release。
- **CI 触发控制**：Push 代码后无需轮询等待 CI 结果。

## 6. 外部代码引用
- 全部引用的代码需要完全遵循对方项目开源规范
+ 提取灵感不受限制

## 7. 全局开发规范
- 代码应当足够精简；剔除冷代码、不会触发的try分支。
- 实现优先级：可读性=可修改性>资源占用（CPU/GPU/MEM/电量消耗）>功能性=运行速度>代码体积>安装包体积>ui美观程度
- 非不要不修改框架，添加功能时仅添加[features](app/src/main/java/com/N/toolkit/features)和core中的描述，有必要（如添加需要的权限）可以修改；对他人工作最轻干扰。