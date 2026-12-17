# RootToolkit (`com.N.toolkit`)

面向 Android 17（`minSdk = 29` / `targetSdk = 37` / `compileSdk = 36`）的轻量级、原生 Material 3 DayNight 风格系统工具箱，采用单 `:app` 模块架构，支持全局预见返回。

> 全部功能已在Android17中经由人类完全验证可用，结果不构成对于未测试的安卓版的兼容性建议。

## 核心功能

- **独立授权中心（`AuthActivity`）**：支持 **Root**（Magisk / KernelSU / APatch）、**Shizuku**（Binder/UserService）、**ADB** 三级权限自适应与热刷新。
- **全局设置与静音监控（`GlobalSettingsFragment` + `ToolboxMonitorService`）**：
  - 静音通知开关及实时温度/功率状态显示。
  - **性能浮窗显示定制**：独立开关控制 FPS、CPU 频率、GPU 频率、充放电功率。
  - **VPN 自动开关私人 DNS**：开启开关时立即读取并记录系统当前 `private_dns_mode` 与 `private_dns_specifier`，VPN 断开后自动写回。
- **App 管理（`AppManagerFragment`）**：
  - 优先按最高可用权限（`ROOT` → `SHIZUKU/ADB UID 2000` → `PackageManager` API）读取应用列表。
  - 冻结使用 `pm disable-user --user 0` 隐藏桌面图标；支持卸载，当 `/system` 为只读（RO）且常规卸载不可用时自动生成 `.replace` Systemless 覆盖移除模块。
- **网络检测服务器（`NetworkToolsFragment`）**：
  - 采用可编辑下拉菜单，默认使用 Cloudflare、Pool NTP、Google、V2EX 等全球自由服务器，并保留可选小米源。
- **系统调度（`SchedulerFragment`）**：
  - 自动联动 `uperf` / `uperfgt` / `/data/powercfg.sh` 等模块；无模块时默认关闭内置调度，开启后可配置各模式频率限制与手动定频。
  - 支持分应用调度与场景规则（调度模式、自动关闭自动亮度、自动开启 GPS）。
- **帧率记录（`PerfMonitorFragment`）**：
  - 紧凑 FPS 浮窗通过 `SurfaceFlinger 1013` / `--latency` 采集真实实时帧率，支持录帧与 CSV 导出。

## 手动编译命令

需要 **JDK 17**、**Android SDK (`platforms;android-36`, `build-tools;36.0.0`)** 与 **Gradle 8.11.1**：

1. **直接编译未签名 Release APK**（输出在 `app/build/outputs/apk/release/`）：
   ```bash
   gradle assembleRelease --no-daemon
   ```

2. **使用固定签名密钥编译已签名 Release APK**（`KEY_PASSWORD` 未设置时自动使用 `KEYSTORE_PASSWORD`）：
   ```bash
   export KEYSTORE_FILE="/path/to/release.keystore"
   export KEYSTORE_PASSWORD="你的Keystore密码"
   export KEY_ALIAS="你的密钥别名"
   # 可选，若生成密钥时未单独设置 keypass 可不填：
   # export KEY_PASSWORD="你的密钥密码"

   gradle assembleRelease --no-daemon
   ```

3. **编译 Debug APK**：
   ```bash
   gradle assembleDebug --no-daemon
   ```
## 许可证
引用请标注来源为本仓库

GNU General Public License v3.0，见 `LICENSE`。
