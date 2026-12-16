package com.toolbox.root.features.scheduler

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.core.ToolboxKit
import com.toolbox.root.databinding.FragmentSchedulerBinding
import kotlinx.coroutines.launch

class SchedulerFragment : Fragment() {
    private var _binding: FragmentSchedulerBinding? = null
    private val binding get() = _binding!!

    private var detectedModules: List<String> = emptyList()
    private var hasUperf = false
    private var hasPowerCfg = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSchedulerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        detectModulesAndRefresh()

        binding.btnModePowersave.setOnClickListener {
            applyUnifiedMode("powersave", "powersave", "cmd power set-mode 1", "已切换至省电模式")
        }
        binding.btnModeBalance.setOnClickListener {
            applyUnifiedMode("balance", "schedutil", "cmd power set-mode 0", "已切换至均衡模式")
        }
        binding.btnModePerformance.setOnClickListener {
            applyUnifiedMode("performance", "schedutil", "cmd power set-mode 0", "已切换至性能模式")
        }
        binding.btnModeFast.setOnClickListener {
            applyUnifiedMode("fast", "performance", "cmd power set-mode 0", "已切换至极速模式")
        }
        binding.btnManualMode.setOnClickListener {
            showManualClusterSelector()
        }
        binding.btnChooseGovernor.setOnClickListener {
            showGovernorPicker()
        }
        binding.btnRefreshCpu.setOnClickListener {
            detectModulesAndRefresh()
        }
    }

    private fun detectModulesAndRefresh() {
        viewLifecycleOwner.lifecycleScope.launch {
            val scanCmd = """
                for m in /data/adb/modules/*; do
                  [ -d "${'$'}m" ] || continue
                  [ -f "${'$'}m/disable" ] && continue
                  id=${'$'}(basename "${'$'}m")
                  case "${'$'}id" in
                    *uperf*|*fas*|*scene*|*yc*|*sched*|*opt*|*perf*|*kernel*|*thermal*)
                      name=${'$'}(grep -m1 '^name=' "${'$'}m/module.prop" 2>/dev/null | cut -d= -f2-)
                      echo "${'$'}id|${'$'}name"
                    ;;
                  esac
                done
                [ -x /data/powercfg.sh ] && echo "powercfg|/data/powercfg.sh"
                [ -f /sdcard/Android/yc/uperf/cur_powermode.txt ] && echo "uperf_cfg|${'$'}(cat /sdcard/Android/yc/uperf/cur_powermode.txt 2>/dev/null)"
            """.trimIndent()
            val scanRes = PrivilegeManager.exec(scanCmd, log = false)
            val lines = scanRes.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
            detectedModules = lines
            hasUperf = lines.any { it.contains("uperf", ignoreCase = true) }
            hasPowerCfg = lines.any { it.startsWith("powercfg|") }

            binding.tvDetectedModules.text = if (lines.isEmpty()) {
                "未检测到第三方调度模块（将直接控制内核 CPU/GPU 节点）"
            } else {
                lines.joinToString("\n") { line ->
                    val parts = line.split("|", limit = 2)
                    "• ${parts[0]}: ${parts.getOrElse(1) { "" }}"
                }
            }

            refreshCpuAndGpuInfo()
        }
    }

    private fun applyUnifiedMode(
        moduleMode: String,
        fallbackGov: String,
        sysCmd: String,
        msg: String
    ) {
        viewLifecycleOwner.lifecycleScope.launch {
            val cmds = mutableListOf<String>()
            if (hasUperf) {
                cmds += "for f in /sdcard/Android/yc/uperf/cur_powermode.txt /data/adb/modules/uperfgt/cur_powermode.txt /data/adb/modules/uperf/cur_powermode.txt; do [ -f \"\$f\" ] && echo \"$moduleMode\" > \"\$f\"; done"
            }
            if (hasPowerCfg) {
                cmds += "sh /data/powercfg.sh $moduleMode"
            }
            cmds += "for g in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor; do [ -w \"\$g\" ] && echo \"$fallbackGov\" > \"\$g\" 2>/dev/null || true; done"
            cmds += sysCmd

            val res = PrivilegeManager.exec(cmds.joinToString("; "))
            toast(if (res.success) msg else "部分节点执行失败: ${res.output}")
            detectModulesAndRefresh()
        }
    }

    private fun showManualClusterSelector() {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = PrivilegeManager.exec("ls -d /sys/devices/system/cpu/cpufreq/policy* 2>/dev/null", log = false)
            val policies = res.output.lines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            val gpuAvailable = ToolboxKit.readSysfs("/sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies")
            val entries = policies.map { p ->
                val name = p.substringAfterLast("/")
                val cpus = ToolboxKit.readSysfs("$p/related_cpus") ?: ""
                "CPU 集群 $name (cores: $cpus)" to p
            }.toMutableList()
            if (!gpuAvailable.isNullOrBlank()) {
                entries.add("GPU (Adreno kgsl-3d0)" to "GPU")
            }

            if (entries.isEmpty()) {
                toast("未找到可调频的 CPU/GPU 节点（需 Root）")
                return@launch
            }

            val titles = entries.map { it.first }.toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("手动模式：选择调控目标")
                .setItems(titles) { _, idx ->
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
            val freqsRaw = ToolboxKit.readSysfs("$policyPath/scaling_available_frequencies") ?: ""
            val govsRaw = ToolboxKit.readSysfs("$policyPath/scaling_available_governors") ?: ""
            val freqs = freqsRaw.split(Regex("\\s+")).filter { it.isNotBlank() }
            val govs = govsRaw.split(Regex("\\s+")).filter { it.isNotBlank() }

            val options = arrayOf(
                "设置最低频率 (scaling_min_freq)",
                "设置最高频率 (scaling_max_freq)",
                "设置调速器 (scaling_governor)"
            )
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
        val options = arrayOf("设置 GPU 最低频率", "设置 GPU 最高频率")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("GPU 手动定频")
            .setItems(options) { _, which ->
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
        if (freqs.isEmpty()) {
            toast("无法读取可用频率列表")
            return
        }
        val labels = freqs.map { raw ->
            val v = raw.toLongOrNull() ?: 0L
            when {
                v > 1_000_000L -> "${v / 1_000_000L} MHz ($raw)"
                v > 1_000L -> "${v / 1_000L} MHz ($raw)"
                else -> "$v MHz"
            }
        }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择$label")
            .setItems(labels) { _, which ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val ok = ToolboxKit.writeSysfs(nodePath, freqs[which])
                    toast(if (ok) "已设置 $label: ${labels[which]}" else "写入失败")
                    refreshCpuAndGpuInfo()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun pickGovAndWrite(govs: List<String>, nodePath: String) {
        if (govs.isEmpty()) {
            toast("无法读取可用调速器")
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("选择调速器")
            .setItems(govs.toTypedArray()) { _, which ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val ok = ToolboxKit.writeSysfs(nodePath, govs[which])
                    toast(if (ok) "已设置调速器: ${govs[which]}" else "写入失败")
                    refreshCpuAndGpuInfo()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showGovernorPicker() {
        viewLifecycleOwner.lifecycleScope.launch {
            val raw = ToolboxKit.readSysfs("/sys/devices/system/cpu/cpu0/cpufreq/scaling_available_governors")
            if (raw.isNullOrBlank()) {
                toast("无法读取可用调速器 (需 Root)")
                return@launch
            }
            val governors = raw.split(Regex("\\s+")).toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("选择全局 CPU 调速器")
                .setItems(governors) { _, which ->
                    applyUnifiedMode("balance", governors[which], "true", "已应用调速器: ${governors[which]}")
                }
                .setNegativeButton("取消", null)
                .show()
        }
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
            "无法读取 CPU/GPU 调度状态（请确认已授予 Root 权限）"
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
