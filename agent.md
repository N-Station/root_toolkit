# agent.md — RootToolbox 协作与 AI Agent 开发指南

本文件为 AI Coding Agent 与人类协作者提供项目上下文、约束红线、构建方法与代码修改规范。

## 1. 项目定位与核心原则
- **目标**：参考 Scene7 打造极简、快速、单 APK 集成的 Android Root/ADB 工具箱。
- **单模块编译**：所有功能全部位于 `:app` 模块内，通过 `features/<name>/` 分包实现物理隔离，**禁止**引入动态插件化、反射热加载或臃肿第三方框架（如 Compose/Hilt/Retrofit/RxJava）。
- **体积与性能**：`arm64-v8a` 单架构裁剪 + Release 开启 `isMinifyEnabled = true` 与 `isShrinkResources = true`。

## 2. 构建与 CI 关键约定
- `compileSdk = 36`，`targetSdk = 37`（Android 17），`minSdk = 28`。
- **为什么 `compileSdk` 设为 `36`**：GitHub Actions `ubuntu-latest` 当前将 API 37 发布为 `platforms;android-37.0`，AGP 8.9.0 的 `checkDebugAarMetadata` 在解析 `37.0` 时会报错；保持 `compileSdk = 36` + `targetSdk = 37` 可在 CI 与本地稳定编译，同时完整启用 Android 17 运行时行为。
- 推送至 `main` 会自动触发 `.github/workflows/build.yml` 产出 `RootToolbox-debug` 与 `RootToolbox-release-unsigned` APK。

## 3. 权限系统架构 (`core/PrivilegeManager.kt`)
- **四级权限模型**（优先级：`ROOT > SHIZUKU > ADB > NONE`）：
  1. `ROOT`：常驻 `su` 守护管道（自动探测 APatch / KernelSU / Magisk）。
     - **重要红线**：探测命令末尾必须保证返回码为 `0`（例如 `command -v apd ksud magisk 2>/dev/null || true`），绝不可使用可能返回 `1` 的 `which` 直接作为 `su` 检测成功条件，否则在 APatch 等单一管理器环境下会误判为无 Root。
  2. `SHIZUKU`：通过 `IShellService.aidl` + `ShellUserService` 绑定 UID 2000 通道。
  3. `ADB`：通过 `adb shell pm grant com.toolbox.root android.permission.WRITE_SECURE_SETTINGS` 授权后，直接调用 `Settings.Global` 读写系统设置（用于 NTP、去感叹号、私人 DNS）。
  4. `NONE`：仅基础只读功能。
- **授权入口**：独立页面 `ui/AuthActivity.kt`（三按钮：Root、Shizuku、ADB 命令/脚本）。
- **调用规范**：所有功能模块必须通过 `PrivilegeManager.exec(...)` 执行命令，禁止私自 `Runtime.exec("su")`。

## 4. UI / UX 规范（Android 17 设置风格）
- **主题**：继承 `Theme.Material3.DayNight.NoActionBar`，使用 `values/colors.xml` 与 `values-night/colors.xml` 的语义化色调。
- **卡片**：列表与分组统一使用 `MaterialCardView`（`cardCornerRadius="20dp"~"24dp"`，`cardElevation="0dp"`，`strokeWidth="0dp"`）。
- **弹窗**：一律使用 `MaterialAlertDialogBuilder`（已配置 28dp 圆角主题），禁止使用旧版 `android.app.AlertDialog` 或 `androidx.appcompat.app.AlertDialog`。
- **Edge-to-Edge**：Activity 必须调用 `enableEdgeToEdge()` 并处理 `WindowInsetsCompat.Type.systemBars()`。

## 5. 新增功能模块 Checklist
1. 在 `features/<module>/` 下创建 `Fragment` 与 `res/layout/fragment_<module>.xml`。
2. 如需后台常驻（如浮窗、网络监听），在 `AndroidManifest.xml` 中声明 `android:foregroundServiceType="specialUse"` 及 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`。
3. 在 `core/ToolMenuRegistry.kt` 中追加 `ToolMenuItem`。
4. 修改后确认本地或 GitHub Actions `gradle assembleDebug assembleRelease` 通过。
