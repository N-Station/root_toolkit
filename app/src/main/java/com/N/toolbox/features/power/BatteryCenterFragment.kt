package com.N.toolbox.features.power

import android.content.Intent
import android.graphics.Color
import android.os.BatteryManager
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolbox.R
import com.N.toolbox.core.BatterySnapshot
import com.N.toolbox.core.ThemeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentBatteryCenterBinding
import com.N.toolbox.features.appmanager.AppManagerHelper
import com.N.toolbox.features.perf.PerfStatsHolder
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class BatteryCenterFragment : Fragment() {
    private var _binding: FragmentBatteryCenterBinding? = null
    private val binding get() = _binding!!

    private var currentTab = 0
    private var curveWindowMs = 0L // 0 = live PerfStatsHolder; >0 = stored samples
    private var appWindowMs = 24L * 3600_000L
    private var latestSnap: BatterySnapshot? = null
    private var latestStore: BatterySessionStore.StoreSnapshot? = null

    private val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBatteryCenterBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        applyNumericStyle()
        setupTabs()
        setupOverviewControls()
        setupCurvesControls()
        setupAppsControls()

        viewLifecycleOwner.lifecycleScope.launch {
            refreshAllData()
            while (isActive) {
                delay(3000L)
                val snap = withContext(Dispatchers.IO) {
                    ToolboxKit.readBatterySnapshot(requireContext())
                }
                latestSnap = snap
                if (currentTab == 0) {
                    renderOverviewLive(snap)
                } else if (currentTab == 2 && curveWindowMs == 0L) {
                    renderCurves()
                }
            }
        }
    }

    private fun applyNumericStyle() {
        listOf(
            binding.tvLiveCurrent,
            binding.tvLiveTemp,
            binding.tvHealthMain,
            binding.tvBriefScore,
            binding.tvOverview24hDelta,
            binding.tvLivePowerVolt
        ).forEach { ThemeManager.styleTextView(it, tabularNumbers = true) }
    }

    private fun setupTabs() {
        binding.toggleBatteryTabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            currentTab = when (checkedId) {
                R.id.btnTabOverview -> 0
                R.id.btnTabHistory -> 1
                R.id.btnTabCurves -> 2
                R.id.btnTabApps -> 3
                R.id.btnTabBrief -> 4
                else -> 0
            }
            binding.sectionOverview.visibility = if (currentTab == 0) View.VISIBLE else View.GONE
            binding.sectionHistory.visibility = if (currentTab == 1) View.VISIBLE else View.GONE
            binding.sectionCurves.visibility = if (currentTab == 2) View.VISIBLE else View.GONE
            binding.sectionApps.visibility = if (currentTab == 3) View.VISIBLE else View.GONE
            binding.sectionBrief.visibility = if (currentTab == 4) View.VISIBLE else View.GONE

            viewLifecycleOwner.lifecycleScope.launch {
                refreshAllData()
            }
        }
    }

    private fun setupOverviewControls() {
        val ctx = requireContext()
        binding.switchTempAlert.isChecked = BatterySessionStore.isTempAlertEnabled(ctx)
        updateThresholdButtonText()

        binding.switchTempAlert.setOnCheckedChangeListener { _, checked ->
            BatterySessionStore.setTempAlertEnabled(requireContext(), checked)
        }

        binding.btnTempThreshold.setOnClickListener {
            val presets = arrayOf("38 ℃", "40 ℃", "42 ℃", "45 ℃")
            val values = floatArrayOf(38f, 40f, 42f, 45f)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("高温提醒阈值")
                .setItems(presets) { _, which ->
                    BatterySessionStore.setTempAlertThreshold(requireContext(), values[which])
                    updateThresholdButtonText()
                }
                .show()
        }
    }

    private fun updateThresholdButtonText() {
        val th = BatterySessionStore.getTempAlertThreshold(requireContext())
        binding.btnTempThreshold.text = String.format(Locale.US, "%.0f ℃", th)
    }

    private fun setupCurvesControls() {
        binding.toggleCurveWindow.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            curveWindowMs = when (checkedId) {
                R.id.btnWin1h -> 3600_000L
                R.id.btnWin6h -> 6L * 3600_000L
                R.id.btnWin24h -> 24L * 3600_000L
                else -> 0L
            }
            renderCurves()
        }

        binding.btnExportBatteryCsv.setOnClickListener {
            exportCsv()
        }
    }

    private fun setupAppsControls() {
        binding.toggleAppWindow.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            appWindowMs = if (checkedId == R.id.btnAppWin7d) 7L * 24L * 3600_000L else 24L * 3600_000L
            viewLifecycleOwner.lifecycleScope.launch { renderApps() }
        }

        binding.btnGrantUsage.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        }
    }

    private suspend fun refreshAllData() {
        val ctx = context ?: return
        val (snap, store) = withContext(Dispatchers.IO) {
            ToolboxKit.readBatterySnapshot(ctx) to BatterySessionStore.loadSnapshot(ctx)
        }
        if (_binding == null) return
        latestSnap = snap
        latestStore = store

        when (currentTab) {
            0 -> renderOverview(snap, store)
            1 -> renderHistory(store)
            2 -> renderCurves()
            3 -> renderApps()
            4 -> renderBrief(snap, store)
        }
    }

    private fun renderOverviewLive(snap: BatterySnapshot) {
        binding.batteryRingView.setState(snap.level, snap.isCharging)
        val statusText = when {
            snap.isFull -> "已充满电"
            snap.isCharging -> "充电中"
            else -> "放电中"
        }
        val speedText = when {
            snap.isCharging && abs(snap.powerW) >= 18f -> "快充"
            snap.isCharging && abs(snap.powerW) >= 8f -> "正常充电"
            snap.isCharging -> "慢充"
            abs(snap.powerW) >= 6f -> "高负载"
            else -> "正常放电"
        }
        binding.tvOverviewStatus.text = statusText
        binding.tvOverviewSpeed.text = "$speedText · ${snap.technology.ifBlank { "Li-ion" }}"
        binding.tvLiveCurrent.text = String.format(Locale.US, "%+.0f mA", snap.currentMa)
        binding.tvLivePowerVolt.text = String.format(Locale.US, "%.2f W · %d mV", snap.powerW, snap.voltageMv)
        binding.tvLiveTemp.text = String.format(Locale.US, "%.1f ℃", snap.tempC)

        // Remaining time estimate
        val capMah = snap.chargeFullMah.takeIf { it > 500f }
            ?: snap.designCapacityMah.takeIf { it > 500f }
            ?: 5000f
        val curMaAbs = abs(snap.currentMa)
        binding.tvOverviewEstimate.text = if (curMaAbs >= 30f) {
            val remainMah = if (snap.isCharging) {
                capMah * (100 - snap.level) / 100f
            } else {
                capMah * snap.level / 100f
            }
            val estMs = ((remainMah / curMaAbs) * 3_600_000f).toLong().coerceAtMost(99L * 3600_000L)
            if (snap.isCharging) {
                "预计充满 ${ToolboxKit.formatDurationShort(estMs)}"
            } else {
                "预计可用 ${ToolboxKit.formatDurationShort(estMs)}"
            }
        } else {
            if (snap.isFull) "电量已满" else "预计可用 --"
        }
    }

    private fun renderOverview(snap: BatterySnapshot, store: BatterySessionStore.StoreSnapshot) {
        renderOverviewLive(snap)

        // 24h level curve & temp min/max
        val samples = store.samples
        if (samples.size >= 2) {
            val levels = samples.map { it.level.toFloat() }
            val times = samples.map { it.ts }
            val accent = ThemeManager.resolveColor(
                requireContext(),
                androidx.appcompat.R.attr.colorPrimary,
                0xFF4DABF7.toInt()
            )
            binding.chartOverviewLevel.setData(levels, accent, "%", times, minSpan = 10f, smooth = true)

            val minT = samples.minOf { it.tempC }
            val maxT = samples.maxOf { it.tempC }
            binding.tvLiveTempRange.text = String.format(Locale.US, "24h 最低 %.1f℃ · 最高 %.1f℃", minT, maxT)

            var plusPct = 0
            var minusPct = 0
            for (i in 1 until samples.size) {
                val d = samples[i].level - samples[i - 1].level
                if (d > 0) plusPct += d else if (d < 0) minusPct += -d
            }
            binding.tvOverview24hDelta.text = "24h 消耗 -${minusPct}% · 充入 +${plusPct}%"
        } else {
            binding.tvLiveTempRange.text = String.format(Locale.US, "当前 %.1f℃", snap.tempC)
            binding.tvOverview24hDelta.text = "24h 采样累计中"
        }

        // Health card
        val estFromSessions = store.sessions
            .filter { it.estimatedCapacityMah > 1000 }
            .take(5)
            .map { it.estimatedCapacityMah }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?.toInt() ?: 0
        val fullMah = snap.chargeFullMah.toInt().takeIf { it > 500 } ?: estFromSessions
        val designMah = snap.designCapacityMah.toInt()
        val healthPct = when {
            snap.healthPercent > 0 -> snap.healthPercent
            fullMah > 500 && designMah > 500 -> ((fullMah * 100f) / designMah).toInt().coerceIn(1, 100)
            else -> 0
        }
        val healthLabel = when {
            snap.healthCode == BatteryManager.BATTERY_HEALTH_OVERHEAT -> "过热"
            snap.healthCode == BatteryManager.BATTERY_HEALTH_DEAD -> "损耗严重"
            healthPct >= 85 || healthPct == 0 -> "良好"
            healthPct >= 75 -> "正常"
            else -> "建议更换"
        }
        binding.tvHealthBadge.text = healthLabel
        binding.tvHealthMain.text = if (healthPct > 0) "$healthPct%" else "良好"
        val cycleText = if (snap.cycleCount > 0) "${snap.cycleCount} 次" else "--"
        val fullText = if (fullMah > 0) "$fullMah mAh" else "--"
        val designText = if (designMah > 0) "$designMah mAh" else "--"
        binding.tvHealthDetail.text = "满充 $fullText / 设计 $designText · 循环 $cycleText"

        // Current Session
        val active = store.activeSession
        if (active != null) {
            val durMs = (System.currentTimeMillis() - active.startTs).coerceAtLeast(1000L)
            val deltaPct = active.currentLevel - active.startLevel
            val sign = if (deltaPct >= 0) "+" else ""
            val hours = (durMs / 3_600_000.0).coerceAtLeast(1.0 / 60.0)
            val ratePctHr = abs(deltaPct) / hours
            binding.tvActiveSessionTitle.text = if (active.isCharging) "当前充电会话" else "当前放电会话"
            binding.tvActiveSessionMain.text = String.format(
                Locale.US,
                "%s%d%% · %.0f mAh · %s (%.1f%%/h)",
                sign,
                deltaPct,
                active.deltaMah,
                ToolboxKit.formatDurationShort(durMs),
                ratePctHr
            )
            binding.tvActiveSessionSub.text = String.format(
                Locale.US,
                "亮屏 %s (%.0f mAh) · 熄屏 %s (%.0f mAh)",
                ToolboxKit.formatDurationShort(active.screenOnMs),
                active.screenOnMah,
                ToolboxKit.formatDurationShort(active.screenOffMs),
                active.screenOffMah
            )
        } else {
            binding.tvActiveSessionTitle.text = "当前会话"
            binding.tvActiveSessionMain.text = "后台监控启动后自动记录"
            binding.tvActiveSessionSub.text = "亮屏 -- · 熄屏 --"
        }
    }

    private fun renderHistory(store: BatterySessionStore.StoreSnapshot) {
        val daily = store.dailyStats.takeLast(10)
        binding.dualBarChartView.setDays(
            daily.map { d ->
                val shortLabel = if (d.dateKey.length >= 10) d.dateKey.substring(5) else d.dateKey
                DualBarChartView.BarDay(shortLabel, d.chargedPct, d.dischargedPct)
            }
        )
        val totalChargedPct = daily.sumOf { it.chargedPct }
        val cycles = totalChargedPct / 100f
        binding.tvHistorySummary.text = String.format(
            Locale.US,
            "%d 次会话 · %.1f 循环",
            store.sessions.size,
            cycles
        )

        val container = binding.containerSessionList
        container.removeAllViews()
        if (store.sessions.isEmpty()) {
            val empty = TextView(requireContext()).apply {
                text = "暂无充放电会话记录（插拔充电器后自动归档）"
                setTextColor(
                    ThemeManager.resolveColor(
                        context,
                        com.google.android.material.R.attr.colorOnSurfaceVariant,
                        Color.GRAY
                    )
                )
                textSize = 13f
                setPadding(8, 24, 8, 24)
            }
            container.addView(empty)
            return
        }

        val dp = resources.displayMetrics.density
        val surfaceCard = ThemeManager.resolveColor(
            requireContext(),
            com.google.android.material.R.attr.colorSurfaceContainer,
            0xFF1F242D.toInt()
        )
        val onSurface = ThemeManager.resolveColor(
            requireContext(),
            com.google.android.material.R.attr.colorOnSurface,
            Color.WHITE
        )
        val onVariant = ThemeManager.resolveColor(
            requireContext(),
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            Color.GRAY
        )

        store.sessions.take(25).forEach { s ->
            val card = MaterialCardView(requireContext()).apply {
                radius = 20f * dp
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(surfaceCard)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
            }
            val box = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                val p = (16 * dp).toInt()
                setPadding(p, (14 * dp).toInt(), p, (14 * dp).toInt())
            }
            val title = TextView(requireContext()).apply {
                val tag = if (s.isCharging) "充电" else "放电"
                text = "$tag · ${s.startLevel}% → ${s.endLevel}% (${ToolboxKit.formatDurationShort(s.durationMs)})"
                setTextColor(if (s.isCharging) 0xFF2EE58D.toInt() else onSurface)
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val line1 = TextView(requireContext()).apply {
                val startStr = timeFmt.format(Date(s.startTs))
                text = String.format(
                    Locale.US,
                    "%s · %.0f mAh · 均 %.1fW / 峰 %.1fW · 峰 %.1f℃",
                    startStr,
                    s.deltaMah,
                    s.avgPowerW,
                    s.peakPowerW,
                    s.peakTempC
                )
                setTextColor(onVariant)
                textSize = 12f
                setPadding(0, (4 * dp).toInt(), 0, 0)
            }
            val line2 = TextView(requireContext()).apply {
                val estStr = if (s.estimatedCapacityMah > 0) " · 估算容量 ${s.estimatedCapacityMah} mAh" else ""
                text = "亮屏 ${ToolboxKit.formatDurationShort(s.screenOnMs)} · 熄屏 ${ToolboxKit.formatDurationShort(s.screenOffMs)}$estStr"
                setTextColor(onVariant)
                textSize = 12f
                setPadding(0, (2 * dp).toInt(), 0, 0)
            }
            box.addView(title)
            box.addView(line1)
            box.addView(line2)
            card.addView(box)
            container.addView(card)
        }
    }

    private fun renderCurves() {
        val powers: List<Float>
        val currents: List<Float>
        val temps: List<Float>
        val times: List<Long>

        if (curveWindowMs == 0L) {
            powers = PerfStatsHolder.powerHistory.value
            temps = PerfStatsHolder.tempHistory.value
            times = PerfStatsHolder.batteryTimestamps.value
            val stored = latestStore?.samples.orEmpty()
            currents = if (stored.size >= 2) stored.takeLast(powers.size.coerceAtLeast(20)).map { it.currentMa } else emptyList()
        } else {
            val cutoff = System.currentTimeMillis() - curveWindowMs
            val filtered = latestStore?.samples.orEmpty().filter { it.ts >= cutoff }
            powers = filtered.map { it.powerW }
            currents = filtered.map { it.currentMa }
            temps = filtered.map { it.tempC }
            times = filtered.map { it.ts }
        }

        val pColor = 0xFF2EE58D.toInt()
        val cColor = ThemeManager.resolveColor(
            requireContext(),
            androidx.appcompat.R.attr.colorPrimary,
            0xFF4DABF7.toInt()
        )
        val tColor = 0xFFE5534B.toInt()

        binding.chartCurvePower.setData(powers, pColor, " W", times, minSpan = 1.0f, smooth = true)
        binding.chartCurveCurrent.setData(currents, cColor, " mA", if (currents.size == times.size) times else emptyList(), minSpan = 100f, smooth = true)
        binding.chartCurveTemp.setData(temps, tColor, " ℃", times, minSpan = 2.0f, smooth = true)

        binding.tvCurvePowerStats.text = formatStats(powers, "W")
        binding.tvCurveCurrentStats.text = formatStats(currents, "mA")
        binding.tvCurveTempStats.text = formatStats(temps, "℃")
    }

    private fun formatStats(list: List<Float>, unit: String): String {
        if (list.isEmpty()) return "均值 -- · 最小 -- · 最大 --"
        val avg = list.average().toFloat()
        val min = list.minOrNull() ?: 0f
        val max = list.maxOrNull() ?: 0f
        return String.format(Locale.US, "均值 %.1f %s · 最小 %.1f %s · 最大 %.1f %s", avg, unit, min, unit, max, unit)
    }

    private suspend fun renderApps() {
        val ctx = context ?: return
        val totalDisMah = latestStore?.dailyStats.orEmpty()
            .takeLast(if (appWindowMs > 24L * 3600_000L) 7 else 1)
            .sumOf { it.consumedMah.toDouble() }
            .toFloat()
        val capMah = latestSnap?.chargeFullMah?.takeIf { it > 500f }
            ?: latestSnap?.designCapacityMah?.takeIf { it > 500f }
            ?: 5000f

        val (granted, items) = AppPowerHelper.loadAppUsage(ctx, appWindowMs, totalDisMah, capMah)
        if (_binding == null) return

        binding.btnGrantUsage.visibility = if (granted) View.GONE else View.VISIBLE
        val container = binding.containerAppUsageList
        container.removeAllViews()

        if (!granted) {
            addSimpleHint(container, "需要“使用情况访问权限”以统计前台应用耗电")
            return
        }
        if (items.isEmpty()) {
            addSimpleHint(container, "所选时间窗口内暂无前台应用耗电记录")
            return
        }

        val dp = resources.displayMetrics.density
        val surfaceCard = ThemeManager.resolveColor(
            requireContext(),
            com.google.android.material.R.attr.colorSurfaceContainer,
            0xFF1F242D.toInt()
        )
        val onSurface = ThemeManager.resolveColor(
            requireContext(),
            com.google.android.material.R.attr.colorOnSurface,
            Color.WHITE
        )
        val onVariant = ThemeManager.resolveColor(
            requireContext(),
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            Color.GRAY
        )
        val maxMah = items.maxOf { it.estimatedMah }.coerceAtLeast(1f)

        items.forEach { item ->
            val card = MaterialCardView(requireContext()).apply {
                radius = 20f * dp
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(surfaceCard)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val p = (14 * dp).toInt()
                setPadding(p, (12 * dp).toInt(), p, (12 * dp).toInt())
            }
            val iv = ImageView(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt())
                item.icon?.let { setImageDrawable(it) }
            }
            val col = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (12 * dp).toInt()
                }
            }
            val tvName = TextView(requireContext()).apply {
                text = item.appName
                setTextColor(onSurface)
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val tvMeta = TextView(requireContext()).apply {
                text = String.format(
                    Locale.US,
                    "%s · %.0f mAh (%.1f%%) · %.1f%%/h",
                    ToolboxKit.formatDurationShort(item.foregroundMs),
                    item.estimatedMah,
                    item.sharePercent,
                    item.drainPctPerHour
                )
                setTextColor(onVariant)
                textSize = 12f
            }
            val bar = ProgressBar(requireContext(), null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = ((item.estimatedMah / maxMah) * 100f).toInt().coerceIn(3, 100)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (6 * dp).toInt()
                ).apply { topMargin = (6 * dp).toInt() }
            }
            col.addView(tvName)
            col.addView(tvMeta)
            col.addView(bar)
            row.addView(iv)
            row.addView(col)
            card.addView(row)
            container.addView(card)
        }
    }

    private fun renderBrief(snap: BatterySnapshot, store: BatterySessionStore.StoreSnapshot) {
        val daily7 = store.dailyStats.takeLast(7)
        val totalConsumedMah = daily7.sumOf { it.consumedMah.toDouble() }.toFloat()
        val totalChargedMah = daily7.sumOf { it.chargedMah.toDouble() }.toFloat()
        val fullCycles = daily7.sumOf { it.chargedPct } / 100f

        val (deepSleepMs, elapsedMs) = ToolboxKit.readDeepSleepStats()
        val deepPct = (deepSleepMs.toFloat() / elapsedMs.toFloat()) * 100f
        binding.tvBriefDeepSleep.text = String.format(
            Locale.US,
            "深度休眠：%s (%.1f%%) / 运行 %s",
            ToolboxKit.formatDurationShort(deepSleepMs),
            deepPct,
            ToolboxKit.formatDurationShort(elapsedMs)
        )

        val peakW = maxOf(
            store.sessions.maxOfOrNull { it.peakPowerW } ?: 0f,
            abs(snap.powerW)
        )
        val peakT = maxOf(
            store.sessions.maxOfOrNull { it.peakTempC } ?: 0f,
            snap.tempC
        )
        val fastCount = store.sessions.count { it.isCharging && it.peakPowerW >= 18f }
        val normalCount = store.sessions.count { it.isCharging && it.peakPowerW < 18f }

        binding.tvBriefTotals.text = String.format(
            Locale.US,
            "7日消耗 %.0f mAh · 充入 %.0f mAh · 循环 %.1f",
            totalConsumedMah,
            totalChargedMah,
            fullCycles
        )
        binding.tvBriefPeaks.text = String.format(
            Locale.US,
            "峰值 %.1f W · 最高 %.1f ℃ · 快充 %d / 常充 %d",
            peakW,
            peakT,
            fastCount,
            normalCount
        )

        // Score & Endurance estimation
        val capMah = snap.chargeFullMah.takeIf { it > 500f }
            ?: snap.designCapacityMah.takeIf { it > 500f }
            ?: 5000f
        val dischargeSessions = store.sessions.filter { !it.isCharging && it.screenOnMs > 60_000L }
        val onMsTotal = dischargeSessions.sumOf { it.screenOnMs }
        val onMahTotal = dischargeSessions.sumOf { it.screenOnMah.toDouble() }.toFloat()
        val offMsTotal = dischargeSessions.sumOf { it.screenOffMs }
        val offMahTotal = dischargeSessions.sumOf { it.screenOffMah.toDouble() }.toFloat()

        val estOnStr = if (onMsTotal > 60_000L && onMahTotal > 10f) {
            val maOn = onMahTotal / (onMsTotal / 3_600_000f)
            ToolboxKit.formatDurationShort(((capMah / maOn) * 3_600_000f).toLong().coerceAtMost(48L * 3600_000L))
        } else {
            "--"
        }
        val estOffStr = if (offMsTotal > 60_000L && offMahTotal > 5f) {
            val maOff = offMahTotal / (offMsTotal / 3_600_000f)
            ToolboxKit.formatDurationShort(((capMah / maOff) * 3_600_000f).toLong().coerceAtMost(240L * 3600_000L))
        } else {
            "--"
        }
        binding.tvBriefEndurance.text = "满电亮屏估算 $estOnStr · 熄屏待机估算 $estOffStr"

        var score = 100
        if (peakT > 42f) score -= 12 else if (peakT > 39f) score -= 5
        if (deepPct < 20f) score -= 10
        if (snap.healthPercent in 1..84) score -= (85 - snap.healthPercent).coerceAtMost(25)
        binding.tvBriefScore.text = "${score.coerceIn(40, 100)} / 100"

        // 7x24 Heatmap
        binding.hourlyHeatmapView.setRows(
            daily7.map { d ->
                val shortLabel = if (d.dateKey.length >= 10) d.dateKey.substring(5) else d.dateKey
                HourlyHeatmapView.HeatRow(shortLabel, d.hourlyDrainMah)
            }
        )
    }

    private fun addSimpleHint(container: LinearLayout, text: String) {
        val tv = TextView(requireContext()).apply {
            this.text = text
            setTextColor(
                ThemeManager.resolveColor(
                    context,
                    com.google.android.material.R.attr.colorOnSurfaceVariant,
                    Color.GRAY
                )
            )
            textSize = 13f
            setPadding(8, 24, 8, 24)
        }
        container.addView(tv)
    }

    private fun exportCsv() {
        val stored = latestStore?.samples.orEmpty()
        val livePowers = PerfStatsHolder.powerHistory.value
        val liveTemps = PerfStatsHolder.tempHistory.value
        val liveTimes = PerfStatsHolder.batteryTimestamps.value

        if (stored.isEmpty() && livePowers.isEmpty()) {
            Toast.makeText(requireContext(), "暂无可导出的采样数据", Toast.LENGTH_SHORT).show()
            return
        }
        val fileName = "battery_power_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.csv"
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        runCatching {
            val csv = buildString {
                appendLine("time,level_pct,power_w,current_ma,temp_c,voltage_mv,charging")
                if (stored.isNotEmpty()) {
                    stored.forEach { s ->
                        appendLine(
                            "${fmt.format(Date(s.ts))},${s.level},${s.powerW},${s.currentMa},${s.tempC},${s.voltageMv},${if (s.isCharging) 1 else 0}"
                        )
                    }
                } else {
                    livePowers.forEachIndexed { idx, w ->
                        val tStr = liveTimes.getOrNull(idx)?.let { fmt.format(Date(it)) } ?: idx.toString()
                        val temp = liveTemps.getOrNull(idx) ?: 0f
                        appendLine("$tStr,0,$w,0,$temp,0,0")
                    }
                }
            }
            AppManagerHelper.saveToDownloads(requireContext(), "RootToolbox/power_logs", fileName, "text/csv") {
                it.write(csv.toByteArray())
            }
        }.onSuccess {
            Toast.makeText(requireContext(), "已导出: Download/RootToolbox/power_logs/$fileName", Toast.LENGTH_SHORT).show()
        }.onFailure { e ->
            ToolboxKit.logFeatureError("电池与功耗", e.message)
            Toast.makeText(requireContext(), "导出失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
