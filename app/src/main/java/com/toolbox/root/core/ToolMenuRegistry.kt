package com.toolbox.root.core

import androidx.fragment.app.Fragment
import com.toolbox.root.features.appmanager.AppManagerFragment
import com.toolbox.root.features.global.GlobalSettingsFragment
import com.toolbox.root.features.network.NetworkToolsFragment
import com.toolbox.root.features.perf.PerfMonitorFragment
import com.toolbox.root.features.scheduler.SchedulerFragment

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
            id = "global_settings",
            title = "全局开关与性能浮窗",
            subtitle = "性能浮窗显示项定制 / 静音监控 / VPN 自动开关私人 DNS",
            requiredMode = PrivilegeMode.NONE,
            creator = { GlobalSettingsFragment() }
        ),
        ToolMenuItem(
            id = "app_manager",
            title = "App 管理",
            subtitle = "软件列表 / 冻结隐藏 / 卸载与模块覆盖 / APK 提取",
            requiredMode = PrivilegeMode.NONE,
            creator = { AppManagerFragment() }
        ),
        ToolMenuItem(
            id = "network_tools",
            title = "网络检测服务器设置",
            subtitle = "NTP 时间服务器 / Captive Portal 网络检测服务器",
            requiredMode = PrivilegeMode.ADB,
            creator = { NetworkToolsFragment() }
        ),
        ToolMenuItem(
            id = "scheduler",
            title = "系统调度",
            subtitle = "自动识别第三方调度模块 (uperf/uperfgt) / 调速器与手动定频",
            requiredMode = PrivilegeMode.ROOT,
            creator = { SchedulerFragment() }
        ),
        ToolMenuItem(
            id = "perf_monitor",
            title = "帧率记录与充放电曲线",
            subtitle = "紧凑 FPS 浮窗录帧 / 帧率与充放电功率曲线 / CSV 导出",
            requiredMode = PrivilegeMode.NONE,
            creator = { PerfMonitorFragment() }
        )
    )
}
