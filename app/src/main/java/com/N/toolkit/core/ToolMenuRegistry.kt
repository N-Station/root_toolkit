package com.N.toolkit.core

import androidx.annotation.DrawableRes
import androidx.fragment.app.Fragment
import com.N.toolkit.R
import com.N.toolkit.features.appmanager.AppManagerFragment
import com.N.toolkit.features.icebox.IceBoxFragment
import com.N.toolkit.features.misc.MiscToolsFragment
import com.N.toolkit.features.network.NetworkToolsFragment
import com.N.toolkit.features.partition.PartitionBackupFragment
import com.N.toolkit.features.perf.PerfMonitorFragment
import com.N.toolkit.features.power.BatteryCenterFragment
import com.N.toolkit.features.scheduler.SchedulerFragment

data class ToolMenuItem(
    val id: String,
    val group: String,
    val title: String,
    val subtitle: String,
    @DrawableRes val iconRes: Int,
    val requiredMode: PrivilegeMode,
    val creator: () -> Fragment
)

object ToolMenuRegistry {
    val items: List<ToolMenuItem> = listOf(
        ToolMenuItem(
            id = "scheduler",
            group = "性能与监控",
            title = "系统调度",
            subtitle = "模式与分应用",
            iconRes = R.drawable.ic_tool_scheduler,
            requiredMode = PrivilegeMode.ROOT,
            creator = { SchedulerFragment() }
        ),
        ToolMenuItem(
            id = "perf_monitor",
            group = "性能与监控",
            title = "帧率记录",
            subtitle = "浮窗与曲线",
            iconRes = R.drawable.ic_tool_fps,
            requiredMode = PrivilegeMode.NONE,
            creator = { PerfMonitorFragment() }
        ),
        ToolMenuItem(
            id = "battery_power",
            group = "性能与监控",
            title = "电池与功耗",
            subtitle = "健康与耗电",
            iconRes = R.drawable.ic_tool_battery,
            requiredMode = PrivilegeMode.NONE,
            creator = { BatteryCenterFragment() }
        ),
        ToolMenuItem(
            id = "app_manager",
            group = "应用与网络",
            title = "App 管理",
            subtitle = "冻结提取卸载",
            iconRes = R.drawable.ic_tool_apps,
            requiredMode = PrivilegeMode.NONE,
            creator = { AppManagerFragment() }
        ),
        ToolMenuItem(
            id = "icebox",
            group = "应用与网络",
            title = "极简冰箱",
            subtitle = "冻结与自动回冻",
            iconRes = R.drawable.ic_tool_apps,
            requiredMode = PrivilegeMode.ROOT,
            creator = { IceBoxFragment() }
        ),
        ToolMenuItem(
            id = "network_tools",
            group = "应用与网络",
            title = "网络检测",
            subtitle = "NTP 与验证源",
            iconRes = R.drawable.ic_tool_network,
            requiredMode = PrivilegeMode.ADB,
            creator = { NetworkToolsFragment() }
        ),
        ToolMenuItem(
            id = "partition_backup",
            group = "底层与工具",
            title = "分区备份",
            subtitle = "镜像读写备份",
            iconRes = R.drawable.ic_tool_partition,
            requiredMode = PrivilegeMode.ROOT,
            creator = { PartitionBackupFragment() }
        ),
        ToolMenuItem(
            id = "misc_tools",
            group = "底层与工具",
            title = "杂项工具",
            subtitle = "WiFi·MAC·ADB",
            iconRes = R.drawable.ic_tool_misc,
            requiredMode = PrivilegeMode.ROOT,
            creator = { MiscToolsFragment() }
        )
    )
}
