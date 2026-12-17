package com.N.toolkit.core

import androidx.fragment.app.Fragment
import com.N.toolkit.features.appmanager.AppManagerFragment
import com.N.toolkit.features.dns.DnsFragment
import com.N.toolkit.features.icebox.IceBoxFragment
import com.N.toolkit.features.misc.MiscToolsFragment
import com.N.toolkit.features.network.NetworkToolsFragment
import com.N.toolkit.features.partition.PartitionBackupFragment
import com.N.toolkit.features.perf.PerfMonitorFragment
import com.N.toolkit.features.power.BatteryCenterFragment
import com.N.toolkit.features.scheduler.SchedulerFragment

data class ToolMenuItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val requiredMode: PrivilegeMode,
    val creator: () -> Fragment
)

object ToolMenuRegistry {
    val items: List<ToolMenuItem> = listOf(
        ToolMenuItem("scheduler", "系统调度", "调度模块 / 定频 / 分应用", PrivilegeMode.ROOT) { SchedulerFragment() },
        ToolMenuItem("perf_monitor", "帧率记录", "浮窗 / 录帧 / 曲线 / CSV", PrivilegeMode.NONE) { PerfMonitorFragment() },
        ToolMenuItem("battery_power", "电池", "健康 / 历史 / 曲线 / 简报", PrivilegeMode.NONE) { BatteryCenterFragment() },
        ToolMenuItem("app_manager", "App 管理", "列表 / 冻结 / 提取 / 卸载", PrivilegeMode.NONE) { AppManagerFragment() },
        ToolMenuItem("icebox", "冰箱", "冻结 / 解冻 / 自动回冻", PrivilegeMode.ROOT) { IceBoxFragment() },
        ToolMenuItem("network_tools", "服务器", "NTP / 204", PrivilegeMode.ADB) { NetworkToolsFragment() },
        ToolMenuItem("dns", "DNS", "私人 DNS / VPN 自动开关", PrivilegeMode.ADB) { DnsFragment() },
        ToolMenuItem("partition_backup", "分区备份", "列表 / 单分区 / 批量 XML", PrivilegeMode.ROOT) { PartitionBackupFragment() },
        ToolMenuItem("misc_tools", "杂项", "Wi-Fi / UFS / MAC / SIM / 熄屏 / ADB", PrivilegeMode.ROOT) { MiscToolsFragment() }
    )
}
