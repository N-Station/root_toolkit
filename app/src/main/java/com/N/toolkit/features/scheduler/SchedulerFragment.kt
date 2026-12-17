package com.N.toolkit.features.scheduler

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.ThemeManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentSchedulerBinding
import com.N.toolkit.features.global.ToolboxMonitorService
import com.N.toolkit.ui.Md3BottomSheet
import com.N.toolkit.ui.SpringMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class SchedulerFragment : Fragment() {
    private var _binding: FragmentSchedulerBinding? = null
    private val binding get() = _binding!!
    private var lastScan: ModuleScanResult = ModuleScanResult(emptyList(), hasUperf = false, hasPowerCfg = false)
    private var suppressSwitch = false
    private var masterEnabled = true
    private var monitorJob: Job? = null

    // 复用缓冲区，避免每 2s 轮询反复分配数组
    private val prevTotal = LongArray(17)
    private val prevIdle = LongArray(17)
    private var hasPrevStat = false

    private data class CoreRowViews(
        val label: TextView,
        val bar: LinearProgressIndicator,
        val pct: TextView,
        val freq: TextView
    )
    private val coreRows = mutableListOf<CoreRowViews>()

    private data class CoreSample(
        val coreIndex: Int,
        val loadPct: Int,
        val curMhz: Int,
        val maxMhz: Int
    )
    private data class TelemetrySnapshot(
        val cpuTotalPct: Int,
        val cpuTempC: Float,
        val gpuMhz: Int,
        val gpuLoadPct: Int,
        val gpuTempC: Float,
        val batteryTempC: Float,
        val governor: String,
        val cores: List<CoreSample>
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSchedulerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        ThemeManager.applyExpressiveTypography(binding.root)
        listOf(
            binding.tvCpuTemp,
            binding.tvCpuLoadPct,
            binding.tvCpuSummarySub,
            binding.tvGpuLoadPct,
            binding.tvGpuFreqMain,
            binding.tvThermalSub
        ).forEach { ThemeManager.styleTextView(it, tabularNumbers = true) }

        binding.swBuiltInScheduler.setOnCheckedChangeListener { v, isChecked ->
            if (!suppressSwitch) {
                SpringMotion.haptic(v)
                masterEnabled = isChecked
                val externalReady = lastScan.hasUperf || lastScan.hasPowerCfg
                if (!externalReady) {
                    SchedulerEngine.setBuiltInEnabled(ctx, isChecked)
                } else if (!isChecked) {
                    viewLifecycleOwner.lifecycleScope.launch {
                        SchedulerEngine.applyMode(ctx, SchedulerMode.DEFAULT, lastScan)
                    }
                }
                updateSchedulerControlsVisibility()
            }
        }

        SpringMotion.attachPressSquish(binding.rowDetectedModules, 0.98f, 0.96f)
        binding.rowDetectedModules.setOnClickListener { v ->
            SpringMotion.haptic(v)
            val items = if (lastScan.modules.isEmpty()) {
                listOf("未检测到第三方调度模块" to "可开启上方开关使用内置调速器/限频调度")
            } else {
                lastScan.modules.map { line ->
                    val parts = line.split("|", limit = 2)
                    parts[0] to parts.getOrElse(1) { "" }
                }
            }
            Md3BottomSheet.showInfoListSheet(
                context = requireContext(),
                title = "已识别调度模块 (${lastScan.modules.size})",
                subtitle = if (lastScan.hasUperf || lastScan.hasPowerCfg) "当前优先通过外部模块执行模式切换" else "当前无外部调度接管接口",
                items = items
            )
        }

        val modeOrder = listOf(
            SchedulerMode.POWERSAVE,
            SchedulerMode.BALANCE,
            SchedulerMode.PERFORMANCE,
            SchedulerMode.FAST
        )
        val initialIdx = modeOrder.indexOf(SchedulerEngine.getLastAppliedMode(ctx)).coerceAtLeast(1)
        binding.segSchedulerMode.setTabs(listOf("省电", "均衡", "性能", "极速"), initialIdx) { idx ->
            switchMode(modeOrder[idx])
        }

        SpringMotion.attachPressSquish(binding.btnRefreshCpu)
        binding.btnConfigModeFreq.setOnClickListener { v -> SpringMotion.haptic(v); showModeFreqConfigurator() }
        binding.btnManualMode.setOnClickListener { v -> SpringMotion.haptic(v); showManualClusterSelector() }
        binding.btnAddAppRule.setOnClickListener { v -> SpringMotion.haptic(v); showAppPickerForRule() }
        binding.btnManageAppRules.setOnClickListener { v -> SpringMotion.haptic(v); showManageAppRulesDialog() }
        binding.btnRefreshCpu.setOnClickListener { v -> SpringMotion.haptic(v); detectModulesAndRefresh() }

        detectModulesAndRefresh()
        refreshAppRulesDisplay()
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) startForegroundMonitor()
    }

    override fun onPause() {
        super.onPause()
        stopForegroundMonitor()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) stopForegroundMonitor() else if (isResumed) startForegroundMonitor()
    }

    private fun startForegroundMonitor() {
        if (monitorJob?.isActive == true || _binding == null) return
        monitorJob = viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refreshCpuAndGpuInfo()
                delay(2000L)
            }
        }
    }

    private fun stopForegroundMonitor() {
        monitorJob?.cancel()
        monitorJob = null
    }

    private fun detectModulesAndRefresh() {
        viewLifecycleOwner.lifecycleScope.launch {
            val ctx = context ?: return@launch
            lastScan = SchedulerEngine.detectModules()
            if (_binding == null) return@launch

            val externalReady = lastScan.hasUperf || lastScan.hasPowerCfg
            masterEnabled = externalReady || SchedulerEngine.isBuiltInEnabled(ctx)
            suppressSwitch = true
            binding.swBuiltInScheduler.isChecked = masterEnabled
            suppressSwitch = false

            binding.tvDetectedModules.text = if (lastScan.modules.isEmpty()) {
                "未检测到第三方模块 · 点击查看说明"
            } else {
                val firstName = lastScan.modules.first().substringBefore("|")
                if (lastScan.modules.size == 1) {
                    "已识别 1 个模块：$firstName"
                } else {
                    "已识别 ${lastScan.modules.size} 个模块（$firstName 等）· 点击查看"
                }
            }
            updateSchedulerControlsVisibility()
            refreshCpuAndGpuInfo()
        }
    }

    private fun updateSchedulerControlsVisibility() {
        val ctx = context ?: return
        val externalReady = lastScan.hasUperf || lastScan.hasPowerCfg
        val builtInReady = SchedulerEngine.isBuiltInEnabled(ctx)
        val enabled = masterEnabled && (externalReady || builtInReady)
        binding.segSchedulerMode.setSegmentsEnabled(enabled)
        binding.btnConfigModeFreq.visibility = if (!externalReady && builtInReady && masterEnabled) View.VISIBLE else View.GONE
        binding.tvSchedulerState.text = when {
            !enabled -> "已停用"
            externalReady -> "已启用 · 外部模块接管"
            else -> "已启用 · 内置调度"
        }
        val stateColor = ThemeManager.resolveColor(
            ctx,
            if (enabled) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurfaceVariant
        )
        binding.tvSchedulerState.setTextColor(stateColor)
    }

    private fun switchMode(mode: SchedulerMode) {
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = SchedulerEngine.applyMode(requireContext(), mode, lastScan)
            toast(if (ok) "已切换：${mode.label}" else "请先启用调度")
            refreshCpuAndGpuInfo()
        }
    }

    private fun showModeFreqConfigurator() {
        val modes = listOf(SchedulerMode.POWERSAVE, SchedulerMode.BALANCE, SchedulerMode.PERFORMANCE, SchedulerMode.FAST)
        val labels = modes.map { it.label }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择要配置限制的模式")
            .setItems(labels) { _, which ->
                showEditProfileDialog(modes[which])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditProfileDialog(mode: SchedulerMode) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = PrivilegeManager.exec("ls -d /sys/devices/system/cpu/cpufreq/policy* 2>/dev/null", log = false)
            val policies = res.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val current = SchedulerEngine.getModeProfile(requireContext(), mode)

            val options = mutableListOf("设置调速器 (当前: ${current.governor.ifBlank { "默认" }})")
            policies.forEach { p ->
                val name = p.substringAfterLast("/")
                val curMax = current.cpuMaxFreqs[name]?.let { "${(it.toLongOrNull() ?: 0L) / 1000} MHz" } ?: "不限制"
                options.add("设置 $name 最高频率 ($curMax)")
            }
            val gpuAvailable = ToolboxKit.readSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies")
            if (!gpuAvailable.isNullOrBlank()) {
                val curGpu = current.gpuMaxFreq.let { if (it.isBlank()) "不限制" else "${(it.toLongOrNull() ?: 0L) / 1_000_000L} MHz" }
                options.add("设置 GPU 最高频率 ($curGpu)")
            }

            MaterialAlertDialogBuilder(requireContext())
                .setTitle("${mode.label} 模式频率限制")
                .setItems(options.toTypedArray()) { _, idx ->
                    when {
                        idx == 0 -> pickProfileGovernor(mode, current)
                        idx <= policies.size -> pickProfileCpuMax(mode, current, policies[idx - 1])
                        else -> pickProfileGpuMax(mode, current, gpuAvailable!!)
                    }
                }
                .setNegativeButton("完成", null)
                .show()
        }
    }

    private fun pickProfileGovernor(mode: SchedulerMode, current: ModeFreqProfile) {
        viewLifecycleOwner.lifecycleScope.launch {
            val raw = ToolboxKit.readSysfs("/sys/devices/system/cpu/cpu0/cpufreq/scaling_available_governors") ?: ""
            val govs = raw.split(Regex("\\s+")).filter { it.isNotBlank() }.toTypedArray()
            if (govs.isEmpty()) {
                toast("无法读取调速器")
                return@launch
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("${mode.label} 调速器")
                .setItems(govs) { _, w ->
                    SchedulerEngine.saveModeProfile(requireContext(), mode, current.copy(governor = govs[w]))
                    toast("已保存")
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun pickProfileCpuMax(mode: SchedulerMode, current: ModeFreqProfile, policyPath: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val name = policyPath.substringAfterLast("/")
            val raw = ToolboxKit.readSysfs("$policyPath/scaling_available_frequencies") ?: ""
            val freqs = raw.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (freqs.isEmpty()) {
                toast("无法读取频率")
                return@launch
            }
            val labels = freqs.map { "${(it.toLongOrNull() ?: 0L) / 1000} MHz" }.toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("$name 最高频率")
                .setItems(labels) { _, w ->
                    val map = current.cpuMaxFreqs.toMutableMap()
                    map[name] = freqs[w]
                    SchedulerEngine.saveModeProfile(requireContext(), mode, current.copy(cpuMaxFreqs = map))
                    toast("已保存")
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun pickProfileGpuMax(mode: SchedulerMode, current: ModeFreqProfile, freqsRaw: String) {
        val freqs = freqsRaw.split(Regex("\\s+")).filter { it.isNotBlank() }
        val labels = freqs.map { "${(it.toLongOrNull() ?: 0L) / 1_000_000L} MHz" }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("GPU 最高频率")
            .setItems(labels) { _, w ->
                SchedulerEngine.saveModeProfile(requireContext(), mode, current.copy(gpuMaxFreq = freqs[w]))
                toast("已保存")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAppPickerForRule() {
        val ctx = requireContext()
        ToolboxKit.showAppPickerDialog(ctx, viewLifecycleOwner.lifecycleScope) { app ->
            val existing = SchedulerEngine.getAppRules(ctx)
                .firstOrNull { it.packageName == app.packageName }
                ?: AppSceneRule(app.packageName, app.appName)
            showEditAppRuleDialog(existing)
        }
    }

    private fun showManageAppRulesDialog() {
        val rules = SchedulerEngine.getAppRules(requireContext())
        if (rules.isEmpty()) {
            toast("暂无应用规则")
            return
        }
        val labels = rules.map { r ->
            val flags = listOfNotNull(
                if (r.mode != SchedulerMode.DEFAULT) r.mode.label else null,
                if (r.disableAutoBrightness) "关自动亮度" else null,
                if (r.autoEnableGps) "开GPS" else null
            ).joinToString(" · ")
            "${r.appName}: $flags"
        }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("管理应用规则")
            .setItems(labels) { _, which ->
                showEditAppRuleDialog(rules[which])
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showEditAppRuleDialog(rule: AppSceneRule) {
        val modes = listOf(
            SchedulerMode.DEFAULT,
            SchedulerMode.POWERSAVE,
            SchedulerMode.FAST,
            SchedulerMode.PERFORMANCE
        )
        var selectedModeIdx = modes.indexOf(rule.mode).coerceAtLeast(0)

        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val cbBrightness = MaterialCheckBox(requireContext()).apply {
            text = "进入时自动关闭自动亮度"
            isChecked = rule.disableAutoBrightness
        }
        val cbGps = MaterialCheckBox(requireContext()).apply {
            text = "进入时自动开启 GPS"
            isChecked = rule.autoEnableGps
        }
        container.addView(cbBrightness)
        container.addView(cbGps)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(rule.appName)
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), selectedModeIdx) { _, which ->
                selectedModeIdx = which
            }
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                SchedulerEngine.upsertAppRule(
                    requireContext(),
                    rule.copy(
                        mode = modes[selectedModeIdx],
                        disableAutoBrightness = cbBrightness.isChecked,
                        autoEnableGps = cbGps.isChecked
                    )
                )
                ToolboxMonitorService.notifyAppRulesChanged(requireContext())
                refreshAppRulesDisplay()
            }
            .setNeutralButton("删除") { _, _ ->
                SchedulerEngine.removeAppRule(requireContext(), rule.packageName)
                ToolboxMonitorService.notifyAppRulesChanged(requireContext())
                refreshAppRulesDisplay()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshAppRulesDisplay() {
        val rules = SchedulerEngine.getAppRules(requireContext())
        binding.tvAppRules.text = if (rules.isEmpty()) {
            "暂无应用规则"
        } else {
            rules.joinToString("\n") { r ->
                val tags = listOfNotNull(
                    if (r.mode != SchedulerMode.DEFAULT) r.mode.label else null,
                    if (r.disableAutoBrightness) "关自动亮度" else null,
                    if (r.autoEnableGps) "开GPS" else null
                ).joinToString(" · ")
                "• ${r.appName}：$tags"
            }
        }
    }

    private fun showManualClusterSelector() {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = PrivilegeManager.exec("ls -d /sys/devices/system/cpu/cpufreq/policy* 2>/dev/null", log = false)
            val policies = res.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val gpuAvailable = ToolboxKit.readSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies")
            val entries = policies.map { p ->
                p.substringAfterLast("/") to p
            }.toMutableList()
            if (!gpuAvailable.isNullOrBlank()) {
                entries.add("GPU (kgsl-3d0)" to "GPU")
            }

            if (entries.isEmpty()) {
                toast("无可用节点")
                return@launch
            }

            MaterialAlertDialogBuilder(requireContext())
                .setTitle("手动定频")
                .setItems(entries.map { it.first }.toTypedArray()) { _, idx ->
                    val target = entries[idx].second
                    if (target == "GPU") {
                        showGpuManualDialog(gpuAvailable!!)
                    } else {
                        showCpuClusterManualDialog(target)
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun showCpuClusterManualDialog(policyPath: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val freqs = (ToolboxKit.readSysfs("$policyPath/scaling_available_frequencies") ?: "")
                .split(Regex("\\s+")).filter { it.isNotBlank() }
            val govs = (ToolboxKit.readSysfs("$policyPath/scaling_available_governors") ?: "")
                .split(Regex("\\s+")).filter { it.isNotBlank() }

            val options = arrayOf("最低频率", "最高频率", "调速器")
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(policyPath.substringAfterLast("/"))
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> pickFreqAndWrite(freqs, "$policyPath/scaling_min_freq", "最低频率")
                        1 -> pickFreqAndWrite(freqs, "$policyPath/scaling_max_freq", "最高频率")
                        2 -> pickGovAndWrite(govs, "$policyPath/scaling_governor")
                    }
                }
                .setNegativeButton("返回", null)
                .show()
        }
    }

    private fun showGpuManualDialog(freqsRaw: String) {
        val freqs = freqsRaw.split(Regex("\\s+")).filter { it.isNotBlank() }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("GPU 定频")
            .setItems(arrayOf("最低频率", "最高频率")) { _, which ->
                val node = if (which == 0) {
                    "/sys/class/kgsl/kgsl-3d0/devfreq/min_freq"
                } else {
                    "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq"
                }
                pickFreqAndWrite(freqs, node, if (which == 0) "GPU 最低频率" else "GPU 最高频率")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickFreqAndWrite(freqs: List<String>, nodePath: String, label: String) {
        if (freqs.isEmpty()) return
        val labels = freqs.map { raw ->
            val v = raw.toLongOrNull() ?: 0L
            when {
                v > 1_000_000L -> "${v / 1_000_000L} MHz"
                v > 1_000L -> "${v / 1_000L} MHz"
                else -> "$v MHz"
            }
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(label)
            .setItems(labels) { _, which ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val ok = ToolboxKit.writeSysfs(nodePath, freqs[which])
                    toast(if (ok) "已设置：${labels[which]}" else "写入失败")
                    refreshCpuAndGpuInfo()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickGovAndWrite(govs: List<String>, nodePath: String) {
        if (govs.isEmpty()) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("调速器")
            .setItems(govs.toTypedArray()) { _, which ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val ok = ToolboxKit.writeSysfs(nodePath, govs[which])
                    toast(if (ok) "已设置：${govs[which]}" else "写入失败")
                    refreshCpuAndGpuInfo()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private suspend fun refreshCpuAndGpuInfo() {
        val ctx = context ?: return
        val snap = withContext(Dispatchers.IO) { readBatchedTelemetry(ctx) }
        if (_binding == null) return

        binding.tvCpuLoadPct.text = "${snap.cpuTotalPct}%"
        binding.progressCpuLoad.setProgressCompat(snap.cpuTotalPct.coerceIn(0, 100), true)
        binding.tvCpuTemp.text = if (snap.cpuTempC > 0f) {
            String.format(Locale.US, "%.1f ℃", snap.cpuTempC)
        } else {
            "--.- ℃"
        }
        val peakMhz = snap.cores.maxOfOrNull { it.curMhz } ?: 0
        binding.tvCpuSummarySub.text = if (snap.cores.isNotEmpty()) {
            "${snap.cores.size} 核 · 峰 $peakMhz MHz"
        } else {
            "-- 核 · 峰 -- MHz"
        }

        binding.tvGpuFreqMain.text = if (snap.gpuMhz > 0) "${snap.gpuMhz} MHz" else "-- MHz"
        binding.tvGpuLoadPct.text = if (snap.gpuLoadPct >= 0) "${snap.gpuLoadPct}%" else "--%"
        binding.progressGpuLoad.setProgressCompat(snap.gpuLoadPct.coerceIn(0, 100), true)
        val batStr = if (snap.batteryTempC > 0f) String.format(Locale.US, "%.1f℃", snap.batteryTempC) else "--.-℃"
        val gpuStr = if (snap.gpuTempC > 0f) String.format(Locale.US, "%.1f℃", snap.gpuTempC) else "--.-℃"
        binding.tvThermalSub.text = "电池 $batStr · GPU $gpuStr"
        binding.tvGovBadge.text = snap.governor.ifBlank { "--" }

        renderCoreBars(snap.cores)
    }

    private fun renderCoreBars(cores: List<CoreSample>) {
        val ctx = context ?: return
        val container = binding.containerCoreBars
        if (coreRows.size != cores.size) {
            container.removeAllViews()
            coreRows.clear()
            val dp = resources.displayMetrics.density
            val onSurface = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurface)
            val onSurfaceVar = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant)
            val primary = ThemeManager.resolveColor(ctx, androidx.appcompat.R.attr.colorPrimary)
            val secondary = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorSecondary)
            val trackBg = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHighest)
            val maxClusterMhz = cores.maxOfOrNull { it.maxMhz } ?: 0

            cores.forEachIndexed { idx, c ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx > 0) topMargin = (8 * dp).toInt()
                    }
                }
                val tvLabel = TextView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams((28 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(onSurface)
                    paint.isFakeBoldText = true
                    ThemeManager.styleTextView(this, tabularNumbers = true)
                }
                val isHighCluster = maxClusterMhz > 0 && c.maxMhz >= (maxClusterMhz * 0.72f)
                val bar = LinearProgressIndicator(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (6 * dp).toInt()
                        marginEnd = (8 * dp).toInt()
                    }
                    max = 100
                    trackThickness = (8 * dp).toInt()
                    trackCornerRadius = (4 * dp).toInt()
                    setIndicatorColor(if (isHighCluster) primary else secondary)
                    trackColor = trackBg
                }
                val tvPct = TextView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                    gravity = Gravity.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(onSurface)
                    paint.isFakeBoldText = true
                    ThemeManager.styleTextView(this, tabularNumbers = true)
                }
                val tvFreq = TextView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams((108 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = (6 * dp).toInt()
                    }
                    gravity = Gravity.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTextColor(onSurfaceVar)
                    ThemeManager.styleTextView(this, tabularNumbers = true)
                }
                row.addView(tvLabel)
                row.addView(bar)
                row.addView(tvPct)
                row.addView(tvFreq)
                container.addView(row)
                coreRows.add(CoreRowViews(tvLabel, bar, tvPct, tvFreq))
            }
        }

        cores.forEachIndexed { idx, c ->
            val v = coreRows.getOrNull(idx) ?: return@forEachIndexed
            v.label.text = "C${c.coreIndex}"
            v.bar.setProgressCompat(c.loadPct.coerceIn(0, 100), true)
            v.pct.text = "${c.loadPct}%"
            v.freq.text = if (c.maxMhz > 0) "${c.curMhz}/${c.maxMhz} MHz" else "${c.curMhz} MHz"
        }
    }

    private suspend fun readBatchedTelemetry(context: android.content.Context): TelemetrySnapshot {
        val batIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batTempC = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f

        val cmd = """
            grep '^cpu' /proc/stat 2>/dev/null | sed 's/^/S|/'
            for c in /sys/devices/system/cpu/cpu[0-9]*; do
              n=${'$'}{c##*cpu}
              cur=${'$'}(cat "${'$'}c/cpufreq/scaling_cur_freq" 2>/dev/null || echo 0)
              max=${'$'}(cat "${'$'}c/cpufreq/cpuinfo_max_freq" 2>/dev/null || cat "${'$'}c/cpufreq/scaling_max_freq" 2>/dev/null || echo 0)
              gov=${'$'}(cat "${'$'}c/cpufreq/scaling_governor" 2>/dev/null || echo "")
              echo "C|${'$'}n|${'$'}cur|${'$'}max|${'$'}gov"
            done
            gfreq=""
            gload="-1"
            for gf in /sys/class/kgsl/kgsl-3d0/devfreq/cur_freq /sys/class/kgsl/kgsl-3d0/gpuclk /sys/devices/platform/*.mali/cur_freq /sys/class/misc/mali0/device/cur_freq /sys/class/devfreq/*gpu*/cur_freq /sys/class/devfreq/*mali*/cur_freq; do
              [ -r "${'$'}gf" ] && gfreq=${'$'}(cat "${'$'}gf" 2>/dev/null) && break
            done
            for gl in /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage /sys/devices/platform/*.mali/utilization /sys/class/misc/mali0/device/utilization; do
              [ -r "${'$'}gl" ] && gload=${'$'}(cat "${'$'}gl" 2>/dev/null | tr -dc '0-9') && break
            done
            echo "G|${'$'}gfreq|${'$'}gload"
            for tz in /sys/class/thermal/thermal_zone*; do
              [ -r "${'$'}tz/type" ] && [ -r "${'$'}tz/temp" ] || continue
              tp=${'$'}(cat "${'$'}tz/type" 2>/dev/null)
              case "${'$'}tp" in
                *cpu*|*BIG*|*MID*|*LITTLE*|*soc*|*gpu*|*g3d*|*mali*)
                  tv=${'$'}(cat "${'$'}tz/temp" 2>/dev/null)
                  echo "T|${'$'}tp|${'$'}tv"
                ;;
              esac
            done
        """.trimIndent()

        val out = PrivilegeManager.exec(cmd, log = false).output
        val coreLoads = HashMap<Int, Int>()
        var totalCpuPct = 0
        val curMhzMap = HashMap<Int, Int>()
        val maxMhzMap = HashMap<Int, Int>()
        var governor = ""
        var gpuMhz = 0
        var gpuLoad = -1
        var cpuTemp = 0f
        var gpuTemp = 0f

        out.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("S|") -> {
                    val parts = line.substring(2).split(Regex("\\s+"))
                    if (parts.size >= 5) {
                        val tag = parts[0]
                        val slot = if (tag == "cpu") 0 else (tag.removePrefix("cpu").toIntOrNull()?.plus(1) ?: -1)
                        if (slot in 0 until prevTotal.size) {
                            var total = 0L
                            for (i in 1 until minOf(parts.size, 9)) {
                                total += parts[i].toLongOrNull() ?: 0L
                            }
                            val idle = (parts[4].toLongOrNull() ?: 0L) + (parts.getOrNull(5)?.toLongOrNull() ?: 0L)
                            if (hasPrevStat) {
                                val dt = total - prevTotal[slot]
                                val di = idle - prevIdle[slot]
                                val pct = if (dt > 0L) (((dt - di).coerceAtLeast(0L) * 100L) / dt).toInt().coerceIn(0, 100) else 0
                                if (slot == 0) totalCpuPct = pct else coreLoads[slot - 1] = pct
                            }
                            prevTotal[slot] = total
                            prevIdle[slot] = idle
                        }
                    }
                }
                line.startsWith("C|") -> {
                    val cols = line.split("|")
                    val idx = cols.getOrNull(1)?.toIntOrNull() ?: return@forEach
                    val curKhz = cols.getOrNull(2)?.toLongOrNull() ?: 0L
                    val maxKhz = cols.getOrNull(3)?.toLongOrNull() ?: 0L
                    curMhzMap[idx] = (curKhz / 1000L).toInt()
                    maxMhzMap[idx] = (maxKhz / 1000L).toInt()
                    if (governor.isBlank()) governor = cols.getOrNull(4).orEmpty()
                }
                line.startsWith("G|") -> {
                    val cols = line.split("|")
                    val rawF = cols.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
                    gpuMhz = when {
                        rawF > 1_000_000L -> (rawF / 1_000_000L).toInt()
                        rawF > 10_000L -> (rawF / 1_000L).toInt()
                        else -> rawF.toInt()
                    }
                    gpuLoad = cols.getOrNull(2)?.trim()?.toIntOrNull() ?: -1
                }
                line.startsWith("T|") -> {
                    val cols = line.split("|")
                    val tp = cols.getOrNull(1).orEmpty().lowercase()
                    val rawT = cols.getOrNull(2)?.trim()?.toFloatOrNull() ?: 0f
                    val deg = if (rawT > 200f) rawT / 1000f else rawT
                    if (deg in 10f..115f) {
                        if (tp.contains("gpu") || tp.contains("g3d") || tp.contains("mali")) {
                            if (deg > gpuTemp) gpuTemp = deg
                        } else {
                            if (deg > cpuTemp) cpuTemp = deg
                        }
                    }
                }
            }
        }
        hasPrevStat = true
        if (gpuMhz <= 0) {
            gpuMhz = ToolboxKit.readGpuFreqMhz()
        }

        val coreList = curMhzMap.keys.sorted().map { idx ->
            CoreSample(
                coreIndex = idx,
                loadPct = coreLoads[idx] ?: 0,
                curMhz = curMhzMap[idx] ?: 0,
                maxMhz = maxMhzMap[idx] ?: 0
            )
        }
        return TelemetrySnapshot(
            cpuTotalPct = totalCpuPct,
            cpuTempC = cpuTemp,
            gpuMhz = gpuMhz,
            gpuLoadPct = gpuLoad,
            gpuTempC = gpuTemp,
            batteryTempC = batTempC,
            governor = governor,
            cores = coreList
        )
    }

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        stopForegroundMonitor()
        coreRows.clear()
        super.onDestroyView()
        _binding = null
    }
}
