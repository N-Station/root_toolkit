package com.N.toolbox.features.power

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import com.N.toolbox.core.ToolboxKit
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
 * 基于 UsageStatsManager + 实测总放电 mAh 的轻量级应用耗电估算器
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
            .take(25)

        val totalFgMs = activeList.sumOf { it.totalTimeInForeground }.coerceAtLeast(1L)
        val capMah = batteryCapacityMah.takeIf { it > 1000f } ?: 5000f
        // Fallback estimate when fresh install has little recorded discharge yet (~320mA avg active draw)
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

            val (label, icon) = try {
                val ai = pm.getApplicationInfo(u.packageName, 0)
                pm.getApplicationLabel(ai).toString() to pm.getApplicationIcon(ai)
            } catch (_: PackageManager.NameNotFoundException) {
                u.packageName to null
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
