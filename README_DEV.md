# RootToolkit 开发文档

## 1. 架构概览与模块化隔离

包名：`com.N.toolkit`（`compileSdk = 36`、`targetSdk = 37`、`minSdk = 28`）。单 `:app` 模块 + `ViewBinding` + `Material Design 3 Expressive (MD3E)`（Dynamic Color / 3 模式深浅色 / 7 色主题调色板 / 无边框色阶容器 / 悬浮胶囊导航栏） + 全局预见返回（`enableOnBackInvokedCallback="true"`），后台监控服务运行在独立 `:bg` 进程并通过包内 `RECEIVER_NOT_EXPORTED` 广播与 `:main` 进程同步。

```text
app/src/main/java/com/N/toolbox/
├── core/
│   ├── PrivilegeManager.kt   # ROOT(3) > SHIZUKU(2) > ADB(1) > NONE(0) 权限仲裁与持久化 Shell
│   ├── ShellUserService.kt   # Shizuku UserService (AIDL)
│   ├── ThemeManager.kt       # MD3E 动态取色 / 深浅色 / 7 色主题 / Google Sans Flex (ROND=100 + tnum)
│   ├── ToolboxKit.kt         # 全局可复用特权、系统工具、电池快照与通用 UI 组件库（含全局应用选择）
│   └── ToolMenuRegistry.kt   # 工具菜单注册表（新模块唯一入口注册点）
├── features/
│   ├── appmanager/           # 高权限 App 读取、冻结/暂停、卸载与系统化模块打包
│   ├── global/               # GlobalSettingsFragment & ToolboxMonitorService (:bg 事件驱动低功耗后台监控/静音通知/高温提醒/VPN DNS/分应用规则)
│   ├── misc/                 # MiscToolsFragment、KeepScreenOnHelper & KeepScreenOnTileService (UFS/Wi-Fi/MAC/SIM/熄屏/5555无线ADB)
│   ├── network/              # NetworkToolsFragment (NTP & HTTP 204 网络检测服务器)
│   ├── partition/            # PartitionBackupFragment (/dev/block/by-name 备份/写入/清空)
│   ├── perf/                 # PerfOverlayService (:bg 进程)、PerfMonitorFragment、PerfStatsHolder、PowerCurveFragment、SimpleLineChartView
│   ├── power/                # BatteryCenterFragment、BatterySessionStore、PowerCharts、AppPowerHelper (总览/历史/曲线/应用耗电/简报)
│   └── scheduler/            # SchedulerEngine & SchedulerFragment (模块联动 / 手动定频 / 分应用调度与自动亮度/GPS)
└── ui/                       # MainActivity / AuthActivity / FloatingPillNavView / ToolboxFragment / HomeFragment / LogsFragment
```

### 模块化开发与最小改动原则
- **高内聚、低耦合**：每个业务功能独立归属在 `features/<module>/` 下；若需同时服务页面与系统组件（如 `MiscToolsFragment` 与 `KeepScreenOnTileService`），应在本模块内抽离共享 Helper（如 `KeepScreenOnHelper`）。
- **对其他模块保持最小改动或零影响**：新增功能模块时，除在 `ToolMenuRegistry.kt` 注册菜单项或按需在 `AndroidManifest.xml` 声明组件外，不应修改或侵入无关功能模块的内部逻辑。
- **跨模块复用优先走 `ToolboxKit`**：多个页面共同依赖的能力（如权限授予、系统设置读写、前台应用探测、电池快照与深度休眠统计、应用选择弹窗与列表过滤）统一沉淀到 `ToolboxKit`，避免在各 Feature 之间产生网状依赖。

## 2. 全局可复用函数库 (`ToolboxKit`)

| 函数签名 | 说明 |
|---|---|
| `execShell(cmd, log)` | 统一特权 Shell 执行入口 |
| `logFeatureError(featureName, rawError)` | 统一功能异常输出至日志页 |
| `grantSelfPermission(context, permission)` | 通过 `pm grant` 自我授予权限 |
| `ensureWriteSecureSettings(context)` | 检查并自动授予 `WRITE_SECURE_SETTINGS` |
| `ensureOverlayPermission(context)` | 优先通过 `appops` 自动授取悬浮窗权限，失败跳转设置 |
| `ensureUsageStatsPermission(context)` | 自动授予 `GET_USAGE_STATS` |
| `readGlobalSetting` / `readSystemSetting` / `readSecureSetting` | 读取系统设置（失败回退特权 shell） |
| `putGlobalSetting` / `putSystemSetting` / `putSecureSetting` | 写入系统设置（失败自动自我授予 `WRITE_SECURE_SETTINGS` 后重试） |
| `isLocationEnabled` / `setLocationEnabled` | 读取与开关系统定位（GPS） |
| `getForegroundApp()` / `observeForegroundApp()` | 获取与监听前台应用包名 |
| `setupAppSelector(...)` / `showAppPickerDialog(...)` | 全局可复用应用列表绑定与选择弹窗（支持搜索、下拉刷新与过滤） |
| `readSysfs(path)` / `writeSysfs(path, value)` | sysfs 节点读写 |
| `readBatterySnapshot(context)` / `readBatteryTempAndPower(context)` | 读取完整电池快照（电量/电压/电流/功率/温度/健康/循环/设计容量，静态容量缓存）与温度功率 |
| `readDeepSleepStats()` / `formatDurationShort(ms)` | 读取系统深度休眠时长与总运行时间，统一时长格式化 |
| `readGpuFreqMhz()` / `getSelinuxStatus()` | 读取 GPU 当前频率（MHz）与 SELinux 状态 |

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
