# RootToolbox 开发文档与协作规范

本文档面向参与 RootToolbox 开发的协作者，约定工程结构、权限调用、菜单注册、Android 17 适配红线及代码提交规范。

---

## 1. 工程结构说明

所有功能均在单 `:app` 模块内以目录物理隔离、编译期统一打包，避免插件化与动态加载带来的体积与兼容性问题：

```text
app/src/main/
├── aidl/com/toolbox/root/
│   └── IShellService.aidl             # Shizuku UserService 跨进程通信接口
├── java/com/toolbox/root/
│   ├── core/
│   │   ├── PrivilegeManager.kt        # 权限状态机、Root 常驻管道、Shizuku 通道、日志缓冲
│   │   ├── ShellUserService.kt        # ADB (UID 2000) 远程执行服务
│   │   └── ToolMenuRegistry.kt        # 静态工具箱菜单注册表
│   ├── ui/
│   │   ├── MainActivity.kt            # 主容器、Edge-to-Edge 适配、顶部权限徽章
│   │   ├── HomeFragment.kt            # 设备与权限概览页
│   │   ├── ToolboxFragment.kt         # 工具箱菜单列表页
│   │   └── LogsFragment.kt            # 命令执行日志页
│   └── features/                      # 各功能模块目录（按功能分包）
│       ├── appmanager/                # App 管理与系统化模块打包
│       ├── network/                   # NTP 与去感叹号
│       ├── scheduler/                 # CPU 系统调度
│       ├── perf/                      # 浮窗性能面板与帧率录制
│       └── vpndns/                    # VPN 联动私人 DNS
└── res/layout/                        # ViewBinding 布局文件
```

---

## 2. 核心接口与开发规范

### 2.1 权限与命令执行规范（强制）
- **禁止**在业务代码中私自调用 `Runtime.getRuntime().exec("su")` 或自行创建 `ProcessBuilder`。
- **必须**统一通过 `PrivilegeManager.exec(command, log = true)` 执行 Shell 命令：
  - 高频轮询类命令（如每秒刷新 CPU 频率、FPS）请传 `log = false`，避免刷屏日志缓冲区。
  - 若功能仅限特定权限，在 UI 层通过 `PrivilegeManager.state.value.mode` 判断并给出友好提示。

### 2.2 新增功能模块步骤
1. 在 `com.toolbox.root.features.<模块名>/` 下新建 Fragment 与对应的 `fragment_<模块名>.xml` 布局。
2. 遵循简洁原则，不引入额外第三方重型库（保持纯 ViewBinding + 协程）。
3. 在 `core/ToolMenuRegistry.kt` 的 `items` 列表中追加一项 `ToolMenuItem`：
   ```kotlin
   ToolMenuItem(
       id = "your_feature_id",
       title = "功能名称",
       subtitle = "简短功能描述",
       requiredMode = PrivilegeMode.ROOT, // NONE / ADB / ROOT
       creator = { YourFeatureFragment() }
   )
   ```
4. 若新增了前台服务或系统权限，需同步更新 `AndroidManifest.xml` 并补齐相应权限声明。

### 2.3 文件导出规范
- 对外导出的文件（APK、系统模块 ZIP、帧率 CSV 等）统一通过 `AppManagerHelper.saveToDownloads(context, subDir, fileName, mimeType)` 写入系统公共 `Download/RootToolbox/<subDir>/` 目录，以兼容 Android 10–17 的分区存储策略，无需申请传统存储权限。

---

## 3. Android 17（API 37）适配红线

1. **禁止使用非公开反射与动态代码加载**：Android 17 禁止通过反射修改 `static final` 字段，并严格限制从可写目录加载外部 `.dex` / `.so` 文件。
2. **前台服务类型声明**：所有前台 Service 必须在 `AndroidManifest.xml` 中显式声明 `android:foregroundServiceType="specialUse"` 及对应的 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 属性，并在 `MainActivity` 引导授予 `POST_NOTIFICATIONS`。
3. **Edge-to-Edge 与大屏自适应**：Activity 与 Fragment 必须正确处理 `WindowInsetsCompat` 系统栏内边距，避免硬编码屏幕方向或固定宽高，确保分屏与大屏窗口缩放正常。
4. **Systemless 模块白名单**：将普通应用转为 `/system/priv-app` 模块时，必须同时打包 `system/etc/permissions/privapp-permissions-<pkg>.xml`，否则 Android 9–17 系统校验会触发开机异常或权限拒绝。

---

## 4. Git 与 CI 协作规范

- **分支与提交格式**：采用 Conventional Commits 规范：
  - `feat:` 新增功能模块或特性
  - `fix:` 修复 Bug 或构建问题
  - `docs:` 更新 README 或开发文档
  - `ci:` 修改 GitHub Actions 工作流
  - `refactor:` 代码重构（不影响外部行为）
- **CI 构建说明**：GitHub Actions 使用 `platforms;android-37.0` 并软链接为 `platforms/android-37`，修改依赖或 Gradle 版本后请确认 Actions 流水线构建通过再合入 `main`。
