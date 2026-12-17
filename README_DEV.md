# RootToolkit 开发文档

## 1. 架构概览与模块化隔离

包名：`com.N.toolkit`（`compileSdk = 36`、`targetSdk = 37`、`minSdk = 28`）。单 `:app` 模块 + `ViewBinding` + `Material Design 3 Expressive (MD3E)`（Dynamic Color / 3 模式深浅色 / 7 色主题调色板 / 无边框色阶容器 / 悬浮胶囊导航栏） + 全局预见返回（`enableOnBackInvokedCallback="true"`），后台监控服务运行在独立 `:bg` 进程并通过包内 `RECEIVER_NOT_EXPORTED` 广播与 `:main` 进程同步。

```text
app/src/main/java/com/N/toolkit/
├── core/
│   ├── AppIconLoader.kt      # 全局应用图标解析与共享 ConcurrentHashMap 内存缓存（禁用态 / APK 归档回退）
│   ├── PrivilegeManager.kt   # ROOT(3) > SHIZUKU(2) > ADB(1) > NONE(0) 权限仲裁与持久化 Shell
│   ├── ShellUserService.kt   # Shizuku UserService (AIDL)
│   ├── ThemeManager.kt       # MD3E 动态取色 / 深浅色 / 7 色主题 / Google Sans Flex (ROND=100 + tnum)
│   ├── ToolboxKit.kt         # 全局可复用特权、系统工具、电池快照与通用 UI 组件库（含全局应用选择）
│   └── ToolMenuRegistry.kt   # 工具菜单注册表（新模块唯一入口注册点）
├── features/
│   ├── appmanager/           # 高权限 App 读取（带全局缓存）、冻结/暂停、卸载与系统化模块打包
│   ├── dns/                  # 独立 DNS 模块（VPN 自动开关私人 DNS + 手动/预制安全 DNS 选择器）
│   ├── global/               # GlobalSettingsFragment & ToolboxMonitorService (:bg 低功耗后台监控/静音通知/高低温提醒)
│   ├── icebox/               # 冰箱（文件夹网格主页 / 独立设置页 / 共享图标缓存 / 轻量冻结状态刷新）
│   ├── misc/                 # MiscToolsFragment、KeepScreenOnHelper & KeepScreenOnTileService (UFS/Wi-Fi/MAC/SIM/熄屏/5555无线ADB)
│   ├── network/              # NetworkToolsFragment (NTP & HTTP 204 服务器)
│   ├── partition/            # PartitionBackupFragment (/dev/block/by-name 纯 shell 解析、缓存与下拉刷新)
│   ├── perf/                 # PerfOverlayService (:bg 进程)、PerfMonitorFragment、PerfStatsHolder、PowerCurveFragment
│   ├── power/                # BatteryCenterFragment、BatterySessionStore、PowerCharts、AppPowerHelper
│   └── scheduler/            # SchedulerEngine & SchedulerFragment
├── ui/                       # MainActivity / AuthActivity / FloatingPillNavView / Md3BottomSheet / SpringMotion / ToolboxFragment / HomeFragment / LogsFragment
└── xposed/                   # 零磁盘文件 Xposed IPC (XposedConfigProvider / XposedConfigReader / 解耦 Hook 模块)
```

### 模块化开发与最小改动原则
- **高内聚、低耦合**：每个业务功能独立归属在 `features/<module>/` 下；若需同时服务页面与系统组件（如 `MiscToolsFragment` 与 `KeepScreenOnTileService`），应在本模块内抽离共享 Helper（如 `KeepScreenOnHelper`）。
- **对其他模块保持最小改动或零影响**：新增功能模块时，除在 `ToolMenuRegistry.kt` 注册菜单项或按需在 `AndroidManifest.xml` 声明组件外，不应修改或侵入无关功能模块的内部逻辑。
- **跨模块复用优先走已有公共工具，不必重复造轮子**。

## 2. 已抽取的全局可复用模块与函数（直接复用，勿重复实现）

| 模块 / 函数签名 | 说明 |
|---|---|
| `AppIconLoader.load(context, packageName, sourceDir)` | 统一解析应用图标（含禁用态与 APK 归档回退）并写入共享 `ConcurrentHashMap` 缓存 |
| `AppIconLoader.getCached(packageName)` / `preload(context, items)` | 同步读取图标缓存 / IO 线程批量预加载图标 |
| `AppManagerHelper.loadApps(context, forceRefresh = false)` | 默认命中 `cachedApps` 内存缓存；下拉刷新传 `forceRefresh = true` |
| `IceBoxHelper.loadManagedApps(context, forceRefresh = false)` | 冰箱应用列表缓存（仅首次无缓存、手动下拉刷新或新增应用时全量重载） |
| `IceBoxHelper.refreshFrozenStates(context)` | 仅刷新已缓存冰箱应用的冻结/启用状态，不重扫全量应用列表 |
| `Md3BottomSheet.showOptionPicker(...)` | 统一底部选项选择器（DNS / NTP / 204 / 国家码等一律复用） |
| `Md3BottomSheet.showActionSheet(...)` / `showInfoListSheet(...)` | 统一底部操作菜单与信息列表弹窗 |
| `SpringMotion.haptic(view)` | 统一触感反馈收口（直接跟随系统设置） |
| `ToolboxKit.execShell(cmd, log)` | 统一特权 Shell 执行入口 |
| `ToolboxKit.logFeatureError(featureName, rawError)` | 统一功能异常输出至日志页 |
| `ToolboxKit.ensureWriteSecureSettings(context)` | 检查并自动授予 `WRITE_SECURE_SETTINGS` |
| `ToolboxKit.ensureOverlayPermission(context)` / `ensureUsageStatsPermission(context)` | 自动授取悬浮窗与使用情况访问权限 |
| `ToolboxKit.read*Setting` / `put*Setting` | 读取/写入 Global、System、Secure 设置（写入失败自动自我授权重试） |
| `ToolboxKit.getForegroundApp()` / `observeForegroundApp()` | 获取与监听前台应用包名 |
| `ToolboxKit.setupAppSelector(...)` / `showAppPickerDialog(...)` | 全局可复用应用列表绑定与选择弹窗（内置搜索、下拉刷新与缓存瞬时渲染） |
| `ToolboxKit.readSysfs(path)` / `writeSysfs(path, value)` | sysfs 节点读写 |
| `ToolboxKit.readBatterySnapshot(context)` / `readBatteryTempAndPower(context)` | 读取电池完整快照与温度功率 |
| `ToolboxKit.readDeepSleepStats()` / `formatDurationShort(ms)` | 深度休眠时长与统一时长格式化 |
| `ToolboxKit.readGpuFreqMhz()` / `getSelinuxStatus()` | 读取 GPU 当前频率（MHz）与 SELinux 状态 |
| `XposedConfigProvider` / `XposedConfigReader` | 零外部文件 Xposed 配置 IPC 通道（禁止写入 `/data/system/*.conf`） |

## 3. GitHub Actions 环境变量与签名配置

Workflow（`.github/workflows/build.yml`）仅在 **手动触发 (`workflow_dispatch`)** 或 **发布新 Release (`release: [published]`)** 时运行，仅编译 Release APK；非 Release 触发时仅在 Actions 页面展示产物，不自动发布。

请在仓库 `Settings -> Secrets and variables -> Actions` 配置以下 Secrets：

| Secret / 环境变量名 | 必填 | 说明 |
|---|---|---|
| `KEYSTORE_BASE64` | 签名必填 | 固定 `.keystore`/`.jks` 文件经 Base64 编码后的单行字符串 |
| `KEYSTORE_PASSWORD` | 签名必填 | Keystore 仓库密码 |
| `KEY_ALIAS` | 签名必填 | 密钥别名（Alias） |
| `KEY_PASSWORD` | 可选 | 密钥密码；未设置或为空时自动回退使用 `KEYSTORE_PASSWORD` |
| `RELEASE_TOKEN` | 可选 | 拥有 `contents: write` 权限的 PAT；不配置时默认使用 `github.token` |
