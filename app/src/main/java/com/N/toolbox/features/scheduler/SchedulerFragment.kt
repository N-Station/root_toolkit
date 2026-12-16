package com.N.toolbox.features.scheduler

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentSchedulerBinding
import com.N.toolbox.features.appmanager.AppAdapter
import com.N.toolbox.features.appmanager.AppManagerHelper
import com.N.toolbox.features.global.ToolboxMonitorService
import kotlinx.coroutines.launch

class SchedulerFragment : Fragment() {
    private var _binding: FragmentSchedulerBinding? = null
    private val binding get() = _binding!!
    private var lastScan: ModuleScanResult = ModuleScanResult(emptyList(), hasUperf = false, hasPowerCfg = false)
    private var suppressSwitch = false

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
        suppressSwitch = true
        binding.swBuiltInScheduler.isChecked = SchedulerEngine.isBuiltInEnabled(ctx)
        suppressSwitch = false

        binding.swBuiltInScheduler.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressSwitch) {
                SchedulerEngine.setBuiltInEnabled(ctx, isChecked)
                updateSchedulerControlsVisibility()
            }
        }

        binding.btnModePowersave.setOnClickListener { switchMode(SchedulerMode.POWERSAVE) }
        binding.btnModeBalance.setOnClickListener { switchMode(SchedulerMode.BALANCE) }
        binding.btnModePerformance.setOnClickListener { switchMode(SchedulerMode.PERFORMANCE) }
        binding.btnModeFast.setOnClickListener { switchMode(SchedulerMode.FAST) }

        binding.btnConfigModeFreq.setOnClickListener { showModeFreqConfigurator() }
        binding.btnManualMode.setOnClickListener { showManualClusterSelector() }
        binding.btnAddAppRule.setOnClickListener { showAppPickerForRule() }
        binding.btnManageAppRules.setOnClickListener { showManageAppRulesDialog() }
        binding.btnRefreshCpu.setOnClickListener { detectModulesAndRefresh() }

        detectModulesAndRefresh()
        refreshAppRulesDisplay()
    }

    private fun detectModulesAndRefresh() {
        viewLifecycleOwner.lifecycleScope.launch {
            lastScan = SchedulerEngine.detectModules()
            binding.tvDetectedModules.text = if (lastScan.modules.isEmpty()) {
                "未检测到第三方模块"
            } else {
                lastScan.modules.joinToString("\n") { line ->
                    val parts = line.split("|", limit = 2)
                    "• ${parts[0]}: ${parts.getOrElse(1) { "" }}"
                }
            }
            binding.swBuiltInScheduler.visibility = if (lastScan.hasUperf || lastScan.hasPowerCfg) {
                View.GONE
            } else {
                View.VISIBLE
            }
            updateSchedulerControlsVisibility()
            refreshCpuAndGpuInfo()
        }
    }

    private fun updateSchedulerControlsVisibility() {
        val externalReady = lastScan.hasUperf || lastScan.hasPowerCfg
        val builtInReady = SchedulerEngine.isBuiltInEnabled(requireContext())
        val enabled = externalReady || builtInReady
        binding.btnModePowersave.isEnabled = enabled
        binding.btnModeBalance.isEnabled = enabled
        binding.btnModePerformance.isEnabled = enabled
        binding.btnModeFast.isEnabled = enabled
        binding.btnConfigModeFreq.visibility = if (!externalReady && builtInReady) View.VISIBLE else View.GONE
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
        viewLifecycleOwner.lifecycleScope.launch {
            var apps = AppManagerHelper.loadApps(requireContext()).filter { !it.isSystem }
            if (apps.isEmpty()) {
                toast("未找到用户应用")
                return@launch
            }
            val ctx = requireContext()
            val container = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 16, 24, 0)
            }
            val etSearch = android.widget.EditText(ctx).apply {
                hint = "搜索应用名或包名"
                setPadding(24, 20, 24, 20)
            }
            val swipeRefresh = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (ctx.resources.displayMetrics.heightPixels * 0.55f).toInt()
                )
            }
            val rv = androidx.recyclerview.widget.RecyclerView(ctx).apply {
                layoutManager = androidx.recyclerview.widget.LinearLayoutManager(ctx)
            }
            swipeRefresh.addView(rv)
            container.addView(etSearch)
            container.addView(swipeRefresh)

            lateinit var dialog: androidx.appcompat.app.AlertDialog
            val adapter = AppAdapter(ctx.packageManager, viewLifecycleOwner.lifecycleScope) { app ->
                dialog.dismiss()
                val existing = SchedulerEngine.getAppRules(ctx)
                    .firstOrNull { it.packageName == app.packageName }
                    ?: AppSceneRule(app.packageName, app.appName)
                showEditAppRuleDialog(existing)
            }
            rv.adapter = adapter
            adapter.submitList(apps)

            fun applyQueryFilter(q: String) {
                val filtered = if (q.isEmpty()) apps else apps.filter {
                    it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
                }
                adapter.submitList(filtered)
            }

            swipeRefresh.setOnRefreshListener {
                viewLifecycleOwner.lifecycleScope.launch {
                    apps = AppManagerHelper.loadApps(ctx).filter { !it.isSystem }
                    val q = etSearch.text?.toString()?.trim()?.lowercase() ?: ""
                    applyQueryFilter(q)
                    swipeRefresh.isRefreshing = false
                }
            }

            etSearch.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    applyQueryFilter(s?.toString()?.trim()?.lowercase() ?: "")
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })

            dialog = MaterialAlertDialogBuilder(ctx)
                .setTitle("选择应用")
                .setView(container)
                .setNegativeButton("取消", null)
                .show()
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
        val cmd = "for p in /sys/devices/system/cpu/cpufreq/policy*; do " +
            "[ -d \"\$p\" ] || continue; " +
            "gov=$(cat \$p/scaling_governor 2>/dev/null); " +
            "cur=$(cat \$p/scaling_cur_freq 2>/dev/null); " +
            "min=$(cat \$p/scaling_min_freq 2>/dev/null); " +
            "max=$(cat \$p/scaling_max_freq 2>/dev/null); " +
            "echo \"$(basename \$p): \$gov | \$((cur/1000)) MHz (\$((min/1000))-\$((max/1000)))\"; " +
            "done"
        val res = PrivilegeManager.exec(cmd, log = false)
        val gpuMhz = ToolboxKit.readGpuFreqMhz()
        val gpuLine = if (gpuMhz > 0) "\nGPU: $gpuMhz MHz" else ""
        binding.tvCpuStatus.text = if (res.success && res.output.isNotBlank()) {
            res.output + gpuLine
        } else {
            "无法读取 CPU/GPU 状态"
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
