package com.N.toolbox.core

import androidx.fragment.app.Fragment
import com.N.toolbox.features.appmanager.AppManagerFragment
import com.N.toolbox.features.global.GlobalSettingsFragment
import com.N.toolbox.features.icebox.IceBoxFragment
import com.N.toolbox.features.misc.MiscToolsFragment
import com.N.toolbox.features.network.NetworkToolsFragment
import com.N.toolbox.features.partition.PartitionBackupFragment
import com.N.toolbox.features.perf.PerfMonitorFragment
import com.N.toolbox.features.perf.PowerCurveFragment
import com.N.toolbox.features.scheduler.SchedulerFragment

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
            id = "icebox",
            title = "极简冰箱",
            subtitle = "应用冻结 / 桌面图标 / LSPosed 自动解冻",
            requiredMode = PrivilegeMode.ROOT,
            creator = { IceBoxFragment() }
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
            subtitle = "刷新率浮窗 / 曲线 / CSV 导出",
            requiredMode = PrivilegeMode.NONE,
            creator = { PerfMonitorFragment() }
        ),
        ToolMenuItem(
            id = "power_curve",
            title = "充放电曲线",
            subtitle = "功率与温度曲线 / CSV 导出",
            requiredMode = PrivilegeMode.NONE,
            creator = { PowerCurveFragment() }
        ),
        ToolMenuItem(
            id = "partition_backup",
            title = "分区备份",
            subtitle = "全部分区查看 / 备份与写入镜像",
            requiredMode = PrivilegeMode.ROOT,
            creator = { PartitionBackupFragment() }
        ),
        ToolMenuItem(
            id = "misc_tools",
            title = "杂项",
            subtitle = "Wi-Fi 密码 / UFS 寿命 / MAC / 运营商地区 / 禁用自动熄屏 / 无线 ADB",
            requiredMode = PrivilegeMode.ROOT,
            creator = { MiscToolsFragment() }
        )
    )
}
