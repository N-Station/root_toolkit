package com.N.toolkit.features.power

import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.BatteryManager
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.slider.RangeSlider
import kotlin.math.roundToInt
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolkit.core.BatterySnapshot
import com.N.toolkit.core.ThemeManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentBatteryCenterBinding
import com.N.toolkit.features.appmanager.AppManagerHelper
import com.N.toolkit.features.perf.PerfStatsHolder
import com.N.toolkit.ui.SpringMotion
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private var curveWindowMs = 0L
    private var latestSnap: BatterySnapshot? = null
    private var latestStore: BatterySessionStore.StoreSnapshot? = null
    private var liveJob: Job? = null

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
        prefillFromStickyBroadcast()
        setupTabs()
        setupOverviewControls()
        setupCurvesControls()

    }

    override fun onResume() {
        super.onResume()
        startLiveMonitor()
    }

    override fun onPause() {
        stopLiveMonitor()
        super.onPause()
    }

    private fun startLiveMonitor() {
        if (liveJob?.isActive == true || _binding == null) return
        liveJob = viewLifecycleOwner.lifecycleScope.launch {
            ToolboxKit.refreshBatteryCapacityWithRoot()
            refreshAllData()
            while (isActive) {
                delay(5000L)
                val snap = withContext(Dispatchers.IO) {
                    ToolboxKit.readBatterySnapshot(requireContext())
                }
                latestSnap = snap
                if (currentTab == 0) {
                    renderOverviewLive(snap)
                    updateTempRangeWithLive(snap)
                } else if (currentTab == 2 && curveWindowMs == 0L) {
                    renderCurves()
                }
            }
        }
    }

    private fun stopLiveMonitor() {
        liveJob?.cancel()
        liveJob = null
    }

    private fun applyNumericStyle() {
        listOf(
            binding.tvLiveCurrent,
            binding.tvLiveTemp,
            binding.tvHealthMain,
            binding.tvBriefScore,
            binding.tvOverview24hDelta,
            binding.tvLivePowerVolt,
            binding.tvTempLowValue,
            binding.tvTempHighValue
        ).forEach { ThemeManager.styleTextView(it, tabularNumbers = true) }
    }

    private fun prefillFromStickyBroadcast() {
        val ctx = context ?: return
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val levelRaw = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (levelRaw < 0) return
        val level = (levelRaw * 100 / scale).coerceIn(0, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val isFull = status == BatteryManager.BATTERY_STATUS_FULL
        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        val voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val tech = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY).orEmpty().ifBlank { "Li-ion" }

        binding.batteryRingView.setState(level, isCharging)
        binding.tvOverviewStatus.text = when {
            isFull -> "已充满电"
            isCharging -> "充电中"
            else -> "放电中"
        }
        binding.tvOverviewSpeed.text = "${if (isCharging) "充电中" else "正常放电"} · $tech"
        if (tempC > 0f) {
            binding.tvLiveTemp.text = String.format(Locale.US, "%.1f ℃", tempC)
        }
        if (voltageMv > 0) {
            binding.tvLivePowerVolt.text = String.format(Locale.US, "-- W · %d mV", voltageMv)
        }
    }

    private fun setupTabs() {
        binding.batteryTabs.setTabs(listOf("总览", "历史", "曲线", "简报"), 0) { idx ->
            currentTab = idx
            val sections = listOf(
                binding.sectionOverview,
                binding.sectionHistory,
                binding.sectionCurves,
                binding.sectionBrief
            )
            sections.forEachIndexed { i, v ->
                if (i == idx) SpringMotion.revealSection(v) else v.visibility = View.GONE
            }
            viewLifecycleOwner.lifecycleScope.launch {
                refreshAllData()
            }
        }
    }

    private fun setupOverviewControls() {
        val ctx = requireContext()
        val enabled = BatterySessionStore.isTempAlertEnabled(ctx)
        val low = snapHalfDegree(BatterySessionStore.getTempAlertLowThreshold(ctx)).coerceIn(10.0f, 49.0f)
        val high = snapHalfDegree(BatterySessionStore.getTempAlertThreshold(ctx)).coerceIn(low + 1.0f, 50.0f)

        binding.switchTempAlert.isChecked = enabled
        binding.tempRangeControls.alpha = if (enabled) 1f else 0.55f
        binding.sliderTempRange.setMinSeparationValue(1.0f)
        binding.sliderTempRange.values = listOf(low, high)
        updateTempRangeLabels(low, high)

        binding.switchTempAlert.setOnCheckedChangeListener { v, checked ->
            SpringMotion.haptic(v)
            BatterySessionStore.setTempAlertEnabled(requireContext(), checked)
            binding.tempRangeControls.animate().alpha(if (checked) 1f else 0.55f).setDuration(180L).start()
        }

        binding.sliderTempRange.addOnChangeListener { slider, _, _ ->
            val vals = slider.values
            if (vals.size >= 2) {
                updateTempRangeLabels(vals[0], vals[1])
            }
        }
        binding.sliderTempRange.addOnSliderTouchListener(object : RangeSlider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: RangeSlider) {}
            override fun onStopTrackingTouch(slider: RangeSlider) {
                val vals = slider.values
                if (vals.size >= 2) {
                    SpringMotion.haptic(slider)
                    BatterySessionStore.setTempAlertRange(requireContext(), vals[0], vals[1])
                    updateTempRangeLabels(vals[0], vals[1])
                }
            }
        })

        SpringMotion.attachPressSquish(binding.tvTempLowValue)
        SpringMotion.attachPressSquish(binding.tvTempHighValue)
        binding.tvTempLowValue.setOnClickListener { v ->
            SpringMotion.haptic(v)
            showTempExactInputDialog(isHigh = false)
        }
        binding.tvTempHighValue.setOnClickListener { v ->
            SpringMotion.haptic(v)
            showTempExactInputDialog(isHigh = true)
        }
    }

    private fun snapHalfDegree(value: Float): Float = (value * 2f).roundToInt() / 2f

    private fun updateTempRangeLabels(lowC: Float, highC: Float) {
        binding.tvTempLowValue.text = String.format(Locale.US, "低温 %.1f ℃", lowC)
        binding.tvTempHighValue.text = String.format(Locale.US, "高温 %.1f ℃", highC)
    }

    private fun showTempExactInputDialog(isHigh: Boolean) {
        val ctx = requireContext()
        val vals = binding.sliderTempRange.values
        val curLow = vals.getOrElse(0) { BatterySessionStore.getTempAlertLowThreshold(ctx) }
        val curHigh = vals.getOrElse(1) { BatterySessionStore.getTempAlertThreshold(ctx) }
        val currentVal = if (isHigh) curHigh else curLow

        val dp = resources.displayMetrics.density
        val container = FrameLayout(ctx).apply {
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (4 * dp).toInt())
        }
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(Locale.US, "%.1f", currentVal))
            setSelection(text.length)
            hint = if (isHigh) "11.0 ~ 50.0 ℃" else "10.0 ~ 49.0 ℃"
        }
        ThemeManager.styleTextView(input, tabularNumbers = true)
        container.addView(input)

        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (isHigh) "精确输入高温阈值 (℃)" else "精确输入低温阈值 (℃)")
            .setMessage("范围 10.0 ~ 50.0 ℃（步进 0.5 ℃），且高温须高于低温至少 1.0 ℃")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                val raw = input.text.toString().trim().toFloatOrNull()
                if (raw == null || raw < 10.0f || raw > 50.0f) {
                    Toast.makeText(ctx, "请输入 10.0 ~ 50.0 之间的有效温度", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val snapped = snapHalfDegree(raw).coerceIn(10.0f, 50.0f)
                val newLow: Float
                val newHigh: Float
                if (isHigh) {
                    if (snapped < curLow + 1.0f) {
                        Toast.makeText(ctx, String.format(Locale.US, "高温阈值须不低于 %.1f ℃", curLow + 1.0f), Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    newLow = curLow
                    newHigh = snapped
                } else {
                    if (snapped > curHigh - 1.0f) {
                        Toast.makeText(ctx, String.format(Locale.US, "低温阈值须不高于 %.1f ℃", curHigh - 1.0f), Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    newLow = snapped
                    newHigh = curHigh
                }
                binding.sliderTempRange.values = listOf(newLow, newHigh)
                updateTempRangeLabels(newLow, newHigh)
                BatterySessionStore.setTempAlertRange(ctx, newLow, newHigh)
                SpringMotion.haptic(binding.sliderTempRange)
            }
            .show()
    }

    private fun setupCurvesControls() {
        binding.curveWindowTabs.setTabs(listOf("实时", "1时", "6时", "24时", "7天"), 0) { idx ->
            curveWindowMs = when (idx) {
                1 -> 3600_000L
                2 -> 6L * 3600_000L
                3 -> 24L * 3600_000L
                4 -> 7L * 24L * 3600_000L
                else -> 0L
            }
            renderCurves()
        }

        SpringMotion.attachPressBounce(binding.btnExportBatteryCsv, 0.94f)
        binding.btnExportBatteryCsv.setOnClickListener {
            exportCsv()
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
            3 -> renderBrief(snap, store)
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

    private fun updateTempRangeWithLive(snap: BatterySnapshot) {
        val samples = latestStore?.samples.orEmpty()
        if (samples.isNotEmpty()) {
            val minT = minOf(samples.minOf { it.tempC }, snap.tempC)
            val maxT = maxOf(samples.maxOf { it.tempC }, snap.tempC)
            binding.tvLiveTempRange.text = String.format(Locale.US, "24h 最低 %.1f℃ · 最高 %.1f℃", minT, maxT)
        } else {
            binding.tvLiveTempRange.text = String.format(Locale.US, "当前 %.1f℃", snap.tempC)
        }
    }

    private fun renderOverview(snap: BatterySnapshot, store: BatterySessionStore.StoreSnapshot) {
        renderOverviewLive(snap)
        updateTempRangeWithLive(snap)

        val samples = store.samples
        if (samples.size >= 2) {
            val levels = samples.map { it.level.toFloat() }
            val times = samples.map { it.ts }
            val accent = ThemeManager.resolveColor(
                requireContext(),
                androidx.appcompat.R.attr.colorPrimary,
                0xFFADC6FF.toInt()
            )
            binding.chartOverviewLevel.setData(levels, accent, "%", times, minSpan = 10f, smooth = true)

            var plusPct = 0
            var minusPct = 0
            for (i in 1 until samples.size) {
                val d = samples[i].level - samples[i - 1].level
                if (d > 0) plusPct += d else if (d < 0) minusPct += -d
            }
            binding.tvOverview24hDelta.text = "24h 消耗 -${minusPct}% · 充入 +${plusPct}%"
        } else {
            binding.tvOverview24hDelta.text = "24h 采样累计中"
        }

        val estFromSessions = store.sessions
            .filter { it.estimatedCapacityMah > 1000 }
            .take(5)
            .map { it.estimatedCapacityMah }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?.toInt() ?: 0
        val designMah = snap.designCapacityMah.toInt()
        val rawFullMah = snap.chargeFullMah.toInt()
        val sysfsFullSane = rawFullMah > 500 && (
            designMah <= 500 || (rawFullMah >= designMah * 0.4f && rawFullMah <= designMah * 1.15f)
        )
        val estFromCounter = if (snap.chargeCounterUah > 0L && snap.level >= 10) {
            ((snap.chargeCounterUah / 1000f) / (snap.level / 100f)).toInt().takeIf { v ->
                v > 500 && (designMah <= 500 || (v >= designMah * 0.4f && v <= designMah * 1.15f))
            } ?: 0
        } else {
            0
        }
        val fullMah = when {
            sysfsFullSane -> rawFullMah
            estFromCounter > 500 -> estFromCounter
            estFromSessions > 500 && (designMah <= 500 || (estFromSessions >= designMah * 0.4f && estFromSessions <= designMah * 1.15f)) -> estFromSessions
            else -> 0
        }
        val healthPct = when {
            fullMah > 500 && designMah > 500 -> ((fullMah * 100f) / designMah).toInt().coerceIn(1, 100)
            snap.healthPercent > 0 -> snap.healthPercent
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
        val daily = store.dailyStats.takeLast(7)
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
            addSimpleHint(container, "暂无充放电会话记录（插拔充电器后自动归档）")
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
                radius = 22f * dp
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
                setTextColor(if (s.isCharging) (if (ThemeManager.isNightModeActive(requireContext())) 0xFF7CC9A3.toInt() else 0xFF2E7D5B.toInt()) else onSurface)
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
            0xFFADC6FF.toInt()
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
            AppManagerHelper.saveToDownloads(requireContext(), "RootToolkit/power_logs", fileName, "text/csv") {
                it.write(csv.toByteArray())
            }
        }.onSuccess {
            Toast.makeText(requireContext(), "已导出: Download/RootToolkit/power_logs/$fileName", Toast.LENGTH_SHORT).show()
        }.onFailure { e ->
            ToolboxKit.logFeatureError("电池与功耗", e.message)
            Toast.makeText(requireContext(), "导出失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroyView() {
        stopLiveMonitor()
        super.onDestroyView()
        _binding = null
    }
}
