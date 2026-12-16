package com.N.toolbox.features.power

import android.app.usage.UsageStatsManager
import android.content.Context
import android.graphics.drawable.Drawable
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.features.appmanager.AppManagerHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AppPowerUsageItem(
    val packageName: String,
    val appName: String,
    val icon: Drawable?,
    val foregroundMs: Long,
    val estimatedMah: Float,
    val sharePercent: Float,
    val drainPctPerHour: Float
)

/**
 * 复用全局 AppManagerHelper 应用名与图标解析的轻量级前台耗电统计器
 */
object AppPowerHelper {
    suspend fun loadAppUsage(
        context: Context,
        windowMs: Long,
        totalDischargedMah: Float,
        batteryCapacityMah: Float
    ): Pair<Boolean, List<AppPowerUsageItem>> = withContext(Dispatchers.IO) {
        val granted = ToolboxKit.ensureUsageStatsPermission(context)
        if (!granted) return@withContext (false to emptyList())

        val usm = context.getSystemService(UsageStatsManager::class.java)
            ?: return@withContext (false to emptyList())
        val end = System.currentTimeMillis()
        val start = end - windowMs
        val stats = runCatching {
            usm.queryAndAggregateUsageStats(start, end)
        }.getOrDefault(emptyMap())

        val activeList = stats.values
            .filter { it.totalTimeInForeground >= 10_000L && it.packageName != context.packageName }
            .sortedByDescending { it.totalTimeInForeground }
            .take(15)

        if (activeList.isEmpty()) return@withContext (true to emptyList())

        // 复用全局 AppManagerHelper 准确获取应用名与源 APK 路径（兼容隐藏/高权限应用）
        val appIndex = AppManagerHelper.loadApps(context).associateBy { it.packageName }

        val totalFgMs = activeList.sumOf { it.totalTimeInForeground }.coerceAtLeast(1L)
        val capMah = batteryCapacityMah.takeIf { it > 1000f } ?: 5000f
        val effectiveTotalMah = if (totalDischargedMah >= 20f) {
            totalDischargedMah
        } else {
            (totalFgMs / 3_600_000f) * 320f
        }

        val pm = context.packageManager
        val items = activeList.map { u ->
            val share = u.totalTimeInForeground.toFloat() / totalFgMs.toFloat()
            val estMah = effectiveTotalMah * share
            val fgHours = (u.totalTimeInForeground / 3_600_000f).coerceAtLeast(0.01f)
            val pctOfCap = (estMah / capMah) * 100f
            val pctPerHour = (pctOfCap / fgHours).coerceIn(0.1f, 99.9f)

            val globalApp = appIndex[u.packageName]
            val label = globalApp?.appName ?: runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(u.packageName, 0)).toString()
            }.getOrDefault(u.packageName)

            val icon = runCatching { pm.getApplicationIcon(u.packageName) }.getOrNull()
                ?: globalApp?.sourceDir?.takeIf { it.isNotBlank() }?.let { apkPath ->
                    runCatching {
                        pm.getPackageArchiveInfo(apkPath, 0)?.applicationInfo?.apply {
                            sourceDir = apkPath
                            publicSourceDir = apkPath
                        }?.loadIcon(pm)
                    }.getOrNull()
                }

            AppPowerUsageItem(
                packageName = u.packageName,
                appName = label,
                icon = icon,
                foregroundMs = u.totalTimeInForeground,
                estimatedMah = estMah,
                sharePercent = pctOfCap,
                drainPctPerHour = pctPerHour
            )
        }
        true to items
    }
}
