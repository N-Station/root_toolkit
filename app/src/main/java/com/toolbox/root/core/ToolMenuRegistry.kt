package com.toolbox.root.core

import androidx.fragment.app.Fragment
import com.toolbox.root.features.appmanager.AppManagerFragment
import com.toolbox.root.features.network.NetworkToolsFragment
import com.toolbox.root.features.perf.PerfMonitorFragment
import com.toolbox.root.features.scheduler.SchedulerFragment
import com.toolbox.root.features.vpndns.VpnDnsFragment

data class ToolMenuItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val requiredMode: PrivilegeMode,
    val creator: () -> Fragment
)

object ToolMenuRegistry {
    val items: List<ToolMenuItem> = listOf(
        ToolMenuItem(
            id = "app_manager",
            title = "App 管理",
            subtitle = "软件列表 / 冻结 / 停用 / APK提取 / 转系统模块",
            requiredMode = PrivilegeMode.NONE,
            creator = { AppManagerFragment() }
        ),
        ToolMenuItem(
            id = "network_tools",
            title = "NTP 与去感叹号",
            subtitle = "NTP 时间服务器配置 / Captive Portal 网络检测设置",
            requiredMode = PrivilegeMode.ADB,
            creator = { NetworkToolsFragment() }
        ),
        ToolMenuItem(
            id = "scheduler",
            title = "系统调度",
            subtitle = "CPU 调速器切换 / 省电・均衡・性能・极速模式",
            requiredMode = PrivilegeMode.ROOT,
            creator = { SchedulerFragment() }
        ),
        ToolMenuItem(
            id = "perf_monitor",
            title = "浮窗性能面板 & 帧率记录",
            subtitle = "实时 FPS・CPU・温度・功耗浮窗 / 帧率 CSV 录制分析",
            requiredMode = PrivilegeMode.NONE,
            creator = { PerfMonitorFragment() }
        ),
        ToolMenuItem(
            id = "vpn_dns",
            title = "VPN 自动开关私人 DNS",
            subtitle = "监听 VPN 连接状态，自动关闭并在断开后恢复私人 DNS",
            requiredMode = PrivilegeMode.ADB,
            creator = { VpnDnsFragment() }
        )
    )
}
