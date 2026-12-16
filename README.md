# RootToolbox

面向 **Android 17（API 37）** 优先适配的极简高性能 Root / ADB 工具箱，参考 Scene7 的交互与定位，采用单模块原生架构、R8 全量压缩与 `arm64-v8a` 单架构裁剪，兼顾小体积与极速响应。

## 核心特性

- **主进程权限状态上报**：实时探测并展示当前工作模式：
  - `ROOT`：常驻 `su` 守护管道（自动识别 KernelSU / APatch / Magisk），毫秒级执行命令，避免反复 `fork su`。
  - `ADB (Shizuku)`：基于 Shizuku `UserService` AIDL 通道（UID 2000），无需 Root 即可使用大部分系统设置与应用管理功能。
  - `无权限`：基础只读模式，支持查看设备信息与软件列表。
- **极致轻量化**：纯 View + ViewBinding + 精简协程，无重型依赖，Release 包启用 R8 混淆与资源收缩。
- **即开即用菜单**：顶部权限状态徽章 + 底部导航（概览 / 工具箱 / 日志），内置执行历史与错误追踪。

## 已内置功能

1. **App 管理**
   - 软件列表：按用户、系统、已冻结/停用、全部多标签筛选，支持应用名/包名实时搜索与图标懒加载缓存。
   - 冻结与停用：支持 `pm suspend + am force-stop` 冻结，以及 `pm disable-user --user 0` 停用与启用。
   - APK 提取：自动识别单 APK 与 Split APKs，分别导出为 `.apk` 或 `.apks` 至 `Download/RootToolbox/apks/`。
   - 转系统应用模块：自动生成 Magisk / KernelSU / APatch 通用 Systemless 模块 ZIP（自动解压 `arm64-v8a` 原生 `.so` 库，并在 `priv-app` 模式下自动扫描并生成 `privapp-permissions-<pkg>.xml` 白名单），Root 模式下支持一键刷入。
2. **NTP 与去感叹号（网络优化）**
   - 一键切换阿里云、腾讯云或自定义 NTP 时间服务器。
   - 一键切换小米/华为 Captive Portal 检测源，或关闭网络检测彻底去除 Wi-Fi/信号感叹号。
3. **系统调度**
   - 实时查看各 CPU 核心当前调速器与频率。
   - 支持省电、均衡（`schedutil`）、性能（`performance`）一键切换及自定义调速器选择。
4. **浮窗性能面板 & 帧率记录**
   - 可拖拽半透明浮窗，实时显示 FPS、CPU0 频率、电池温度与实时功耗（W）。
   - 支持一键录制帧率并导出 CSV 至 `Download/RootToolbox/fps_logs/`，自动统计 Avg FPS、1% Low、Min/Max。
5. **VPN 自动开关私人 DNS**
   - 前台服务监听 `TRANSPORT_VPN` 网络状态：VPN 连接时自动关闭 `private_dns_mode`，断开后自动恢复为「自动」或预设的 DoT 主机名。

## 构建与部署

- **GitHub Actions 自动构建**：推送代码至 `main` / `master` 分支或手动触发 `workflow_dispatch`，即可在 Actions Artifacts 中下载 `RootToolbox-debug` 与 `RootToolbox-release-unsigned` APK。
- **本地构建**：使用 Android Studio（安装 Android 17 / API 37 SDK 与 JDK 17）打开根目录，执行 `gradle assembleDebug` 即可。

更多开发规范与模块扩展方式请参阅 [开发文档与规范 (README_DEV.md)](README_DEV.md)。
