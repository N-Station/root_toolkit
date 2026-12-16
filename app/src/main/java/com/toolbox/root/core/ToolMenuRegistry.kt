package com.toolbox.root.core

import androidx.fragment.app.Fragment
import com.toolbox.root.features.appmanager.AppManagerFragment
import com.toolbox.root.features.global.GlobalSettingsFragment
import com.toolbox.root.features.network.NetworkToolsFragment
import com.toolbox.root.features.perf.PerfMonitorFragment
import com.toolbox.root.features.perf.PowerCurveFragment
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
            title = "全局设置",
            subtitle = "性能浮窗 / 静音通知 / VPN 私人 DNS",
            requiredMode = PrivilegeMode.NONE,
            creator = { GlobalSettingsFragment() }
        ),
        ToolMenuItem(
            id = "app_manager",
            title = "App 管理",
            subtitle = "列表 / 冻结 / 卸载与模块覆盖 / 提取",
            requiredMode = PrivilegeMode.NONE,
            creator = { AppManagerFragment() }
        ),
        ToolMenuItem(
            id = "network_tools",
            title = "网络检测服务器",
            subtitle = "NTP 与网络检测服务器配置",
            requiredMode = PrivilegeMode.ADB,
            creator = { NetworkToolsFragment() }
        ),
        ToolMenuItem(
            id = "scheduler",
            title = "系统调度",
            subtitle = "调度模块 / 模式定频 / 分应用规则",
            requiredMode = PrivilegeMode.ROOT,
            creator = { SchedulerFragment() }
        ),
        ToolMenuItem(
            id = "perf_monitor",
            title = "帧率记录",
            subtitle = "FPS 浮窗 / 帧率曲线 / CSV 导出",
            requiredMode = PrivilegeMode.NONE,
            creator = { PerfMonitorFragment() }
        ),
        ToolMenuItem(
            id = "power_curve",
            title = "充放电曲线",
            subtitle = "实时温度功率 / 曲线 / CSV 导出",
            requiredMode = PrivilegeMode.NONE,
            creator = { PowerCurveFragment() }
        )
    )
}
