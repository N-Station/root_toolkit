# RootToolbox 开发文档

## 1. 架构概览

包名：`com.N.toolbox`（`compileSdk = 36`、`targetSdk = 37`、`minSdk = 28`）。单 `:app` 模块 + `ViewBinding` + `Material 3 DayNight` + 全局预见返回（`enableOnBackInvokedCallback="true"`）。

```text
app/src/main/java/com/N/toolbox/
├── core/
│   ├── PrivilegeManager.kt   # ROOT(3) > SHIZUKU(2) > ADB(1) > NONE(0) 权限仲裁与持久化 Shell
│   ├── ShellUserService.kt   # Shizuku UserService (AIDL)
│   ├── ToolboxKit.kt         # 全局可复用特权与系统工具函数库
│   └── ToolMenuRegistry.kt   # 工具菜单注册表
├── features/
│   ├── appmanager/           # 高权限 App 读取、pm disable 冻结、卸载与 .replace 模块生成
│   ├── global/               # GlobalSettingsFragment & ToolboxMonitorService
│   ├── network/              # NTP & 网络检测服务器下拉菜单配置
│   ├── perf/                 # PerfOverlayService (SurfaceFlinger 1013 实时 FPS) / PowerCurveFragment / SimpleLineChartView
│   └── scheduler/            # SchedulerEngine & SchedulerFragment (模块联动 / 手动定频 / 分应用规则)
└── ui/                       # MainActivity / AuthActivity / ToolboxFragment / HomeFragment / LogsFragment
```

## 2. 全局可复用函数库 (`ToolboxKit`)

| 函数签名 | 说明 |
|---|---|
| `execShell(cmd, log)` | 统一特权 Shell 执行入口 |
| `grantSelfPermission(context, permission)` | 通过 `pm grant` 自我授予权限 |
| `ensureWriteSecureSettings(context)` | 检查并自动授予 `WRITE_SECURE_SETTINGS` |
| `ensureOverlayPermission(context)` | 优先通过 `appops` 自动授取悬浮窗权限，失败跳转设置 |
| `ensureUsageStatsPermission(context)` | 自动授予 `GET_USAGE_STATS` |
| `readGlobalSetting` / `readSystemSetting` / `readSecureSetting` | 读取系统设置（失败回退特权 shell） |
| `putGlobalSetting` / `putSystemSetting` / `putSecureSetting` | 写入系统设置（失败自动自我授予 `WRITE_SECURE_SETTINGS` 后重试） |
| `getForegroundApp()` / `observeForegroundApp()` | 获取与监听前台应用包名 |
| `readSysfs(path)` / `writeSysfs(path, value)` | sysfs 节点读写 |
| `readBatteryTempAndPower(context)` | 读取电池温度（℃）与实时充放电功率（W） |
| `readGpuFreqMhz()` | 读取 GPU 当前频率（MHz） |

## 3. GitHub Actions 环境变量与签名配置

Workflow（`.github/workflows/build.yml`）仅在 **手动触发 (`workflow_dispatch`)** 或 **发布新 Release (`release`)** 时运行。请在仓库 `Settings -> Secrets and variables -> Actions` 配置以下 Secrets（对应环境变量）：

| Secret / 环境变量名 | 必填 | 说明 |
|---|---|---|
| `KEYSTORE_BASE64` | 签名必填 | 固定 `.jks`/`.keystore` 文件经 Base64 编码后的单行字符串 |
| `KEYSTORE_PASSWORD` | 签名必填 | Keystore 仓库密码 |
| `KEY_ALIAS` | 签名必填 | 密钥别名（Alias） |
| `KEY_PASSWORD` | 签名必填 | 密钥密码 |
| `RELEASE_TOKEN` | 可选 | 拥有 `contents: write` 权限的 PAT；不配置时默认使用 `github.token`（需确保仓库 Actions Workflow 权限为 Read and write） |

本地环境变量（构建脚本读取）：`KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。
