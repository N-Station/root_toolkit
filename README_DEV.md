# RootToolbox 开发文档

## 1. 架构概览

项目采用单 `:app` 模块 + `ViewBinding` + `Material 3 DayNight`（Android 17 设置风格，`22dp` 卡片圆角、`28dp` 弹窗圆角）：

```text
app/src/main/java/com/toolbox/root/
├── core/
│   ├── PrivilegeManager.kt   # ROOT(3) > SHIZUKU(2) > ADB(1) > NONE(0) 权限仲裁与持久化 Shell
│   ├── ShellUserService.kt   # Shizuku UserService (AIDL)
│   ├── ToolboxKit.kt         # 全局可复用特权与系统工具函数库
│   └── ToolMenuRegistry.kt   # 工具菜单注册表
├── features/
│   ├── appmanager/           # 高权限 App 读取、pm disable 冻结、卸载与 .replace 模块生成
│   ├── global/               # GlobalSettingsFragment & ToolboxMonitorService (静音温功耗监控 + VPN DNS)
│   ├── network/              # NTP & Captive Portal 下拉菜单配置（默认全球自由服务器 + 小米源）
│   ├── perf/                 # PerfOverlayService (紧凑 FPS 胶囊) & SimpleLineChartView & CSV 导出
│   └── scheduler/            # uperf/uperfgt/powercfg 检测与手动 CPU/GPU 定频
└── ui/
    ├── MainActivity.kt       # 入口 + 自动启动静音监控服务
    ├── AuthActivity.kt       # Root / Shizuku / ADB 三合一授权页
    ├── ToolboxFragment.kt    # 权限不足自动置灰禁用的菜单列表
    ├── HomeFragment.kt
    └── LogsFragment.kt
```

## 2. 全局可复用函数库 (`ToolboxKit`)

`com.toolbox.root.core.ToolboxKit` 封装了可在任意功能模块复用的核心系统调用：

| 函数签名 | 权限要求 | 说明 |
|---|---|---|
| `suspend fun execShell(cmd: String, log: Boolean = true): ShellResult` | `SHIZUKU` / `ROOT` | 统一特权 Shell 执行入口，自动走 `PrivilegeManager` 最高可用通道 |
| `suspend fun grantSelfPermission(context: Context, permission: String): Boolean` | `SHIZUKU` / `ROOT` | 通过 `pm grant <pkg> <permission>` 为自身授予运行时/受保护权限 |
| `suspend fun ensureOverlayPermission(context: Context): Boolean` | 无（有特权则自动授予） | 优先通过 `appops set <pkg> SYSTEM_ALERT_WINDOW allow` 自动授取，失败再跳转系统设置 |
| `suspend fun ensureUsageStatsPermission(context: Context): Boolean` | 无（有特权则自动授予） | 自动授予 `GET_USAGE_STATS` 权限 |
| `suspend fun getForegroundApp(): String?` | `SHIZUKU` / `ROOT` | 解析 `dumpsys activity activities` 获取当前前台应用包名 |
| `fun observeForegroundApp(intervalMs: Long = 1500L): Flow<String?>` | `SHIZUKU` / `ROOT` | 持续监听前台应用包名变化流（`distinctUntilChanged`） |
| `suspend fun readSysfs(path: String): String?` | 无（失败回退特权） | 读取 sysfs 节点内容，无读取权限时自动通过 `cat` 回退 |
| `suspend fun writeSysfs(path: String, value: String): Boolean` | `ROOT` | 写入 sysfs 节点（如 `scaling_min_freq`、`scaling_governor`） |
| `fun readBatteryTempAndPower(context: Context): Pair<Float, Float>` | 无 | 读取电池温度（℃）与充放电功率（`W`，放电为负值 `-`，充电为正值） |
| `suspend fun readGpuFreqMhz(): Int` | 无（失败回退特权） | 读取 GPU 当前频率（MHz） |

## 3. 编码与网络规范

1. **网络服务器规范**：项目内所有默认 NTP 与网络检测服务器必须优先使用全球可访问、非中国大陆的自由/无日志服务（如 Cloudflare、Pool NTP、Google、V2EX、Quad9），仅可额外提供小米源作为可选预设，禁止内置其他中国大陆商业云服务地址。
2. **后台服务规范**：Android 14–17 必须声明 `FOREGROUND_SERVICE_SPECIAL_USE` 与 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`。`ToolboxMonitorService` 使用 `IMPORTANCE_LOW` 静音通知。
3. **编译环境**：`compileSdk = 36`、`targetSdk = 37`（规避 CI `android-37.0` 非整数 `ApiLevel` 与 AGP 8.9.0 元数据校验冲突）。
