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
import com.toolbox.root.databinding.FragmentSchedulerBinding
import kotlinx.coroutines.launch

class SchedulerFragment : Fragment() {
    private var _binding: FragmentSchedulerBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSchedulerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        refreshCpuInfo()

        binding.btnModePowersave.setOnClickListener {
            applyPreset("powersave", "cmd power set-mode 1", "已切换至省电调度")
        }
        binding.btnModeBalance.setOnClickListener {
            applyPreset("schedutil", "cmd power set-mode 0", "已切换至均衡调度 (schedutil)")
        }
        binding.btnModePerformance.setOnClickListener {
            applyPreset("performance", "cmd power set-mode 0", "已切换至性能调度 (performance)")
        }
        binding.btnChooseGovernor.setOnClickListener {
            showGovernorPicker()
        }
        binding.btnRefreshCpu.setOnClickListener {
            refreshCpuInfo()
        }
    }

    private fun applyPreset(governor: String, extraCmd: String, msg: String) {
        val cmd = "for g in /sys/devices/system/cpu/cpu*/cpufreq/scaling_governor; do [ -w \"\$g\" ] && echo \"$governor\" > \"\$g\" 2>/dev/null || true; done; $extraCmd"
        viewLifecycleOwner.lifecycleScope.launch {
            val res = PrivilegeManager.exec(cmd)
            toast(if (res.success) msg else "执行失败: ${res.output}")
            refreshCpuInfo()
        }
    }

    private fun showGovernorPicker() {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = PrivilegeManager.exec("cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_available_governors", log = false)
            if (!res.success || res.output.isBlank()) {
                toast("无法读取可用调速器 (需 Root)")
                return@launch
            }
            val governors = res.output.trim().split(Regex("\\s+")).toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("选择全局 CPU 调速器")
                .setItems(governors) { _, which ->
                    applyPreset(governors[which], "true", "已应用调速器: ${governors[which]}")
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun refreshCpuInfo() {
        viewLifecycleOwner.lifecycleScope.launch {
            val cmd = "for c in /sys/devices/system/cpu/cpu[0-9]*; do " +
                "gov=$(cat \$c/cpufreq/scaling_governor 2>/dev/null); " +
                "cur=$(cat \$c/cpufreq/scaling_cur_freq 2>/dev/null); " +
                "[ -n \"\$gov\" ] && echo \"\$(basename \$c): \$gov · \$((cur/1000)) MHz\"; " +
                "done"
            val res = PrivilegeManager.exec(cmd, log = false)
            binding.tvCpuStatus.text = if (res.success && res.output.isNotBlank()) {
                res.output
            } else {
                "无法读取 CPU 调度状态（请确认已授予 Root 权限）"
            }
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
