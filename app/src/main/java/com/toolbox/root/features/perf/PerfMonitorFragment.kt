package com.toolbox.root.features.perf

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.toolbox.root.core.ToolboxKit
import com.toolbox.root.features.appmanager.AppManagerHelper
import com.toolbox.root.databinding.FragmentPerfMonitorBinding
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PerfMonitorFragment : Fragment() {
    private var _binding: FragmentPerfMonitorBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPerfMonitorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnToggleOverlay.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val granted = ToolboxKit.ensureOverlayPermission(requireContext())
                if (!granted) {
                    Toast.makeText(requireContext(), "请在系统设置中允许悬浮窗权限", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (PerfStatsHolder.overlayRunning.value) {
                    requireContext().stopService(Intent(requireContext(), PerfOverlayService::class.java))
                } else {
                    ContextCompat.startForegroundService(
                        requireContext(),
                        Intent(requireContext(), PerfOverlayService::class.java)
                    )
                }
            }
        }

        binding.btnToggleRecord.setOnClickListener {
            if (!PerfStatsHolder.overlayRunning.value) {
                Toast.makeText(requireContext(), "请先开启浮窗", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val intent = Intent(requireContext(), PerfOverlayService::class.java).apply {
                action = PerfOverlayService.ACTION_TOGGLE_RECORD
            }
            requireContext().startService(intent)
        }

        binding.btnExportPowerCsv.setOnClickListener {
            val samples = PerfStatsHolder.powerHistory.value
            if (samples.isEmpty()) {
                Toast.makeText(requireContext(), "暂无充放电采样数据", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val fileName = "power_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.csv"
            runCatching {
                val csv = buildString {
                    appendLine("index,power_w")
                    samples.forEachIndexed { i, w -> appendLine("$i,$w") }
                }
                AppManagerHelper.saveToDownloads(requireContext(), "RootToolbox/power_logs", fileName, "text/csv") {
                    it.write(csv.toByteArray())
                }
            }.onSuccess {
                Toast.makeText(requireContext(), "已导出: Download/RootToolbox/power_logs/$fileName", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(requireContext(), "导出失败: ${it.message}", Toast.LENGTH_SHORT).show()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.overlayRunning.collect { running ->
                binding.btnToggleOverlay.text = if (running) "关闭浮窗" else "开启浮窗"
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.isRecording.collect { rec ->
                binding.btnToggleRecord.text = if (rec) "停止并导出 CSV" else "开始录帧"
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.fpsHistory.collect { samples ->
                binding.chartFps.setData(samples, Color.parseColor("#0B57D0"), " FPS")
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.powerHistory.collect { samples ->
                binding.chartPower.setData(samples, Color.parseColor("#2E7D32"), " W")
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.lastSummary.collect { summary ->
                binding.tvFpsSummary.text = if (summary == null) {
                    "点击浮窗或上方按钮开始录帧，CSV 自动保存至 Download/RootToolbox/fps_logs/"
                } else {
                    "最近录制: ${summary.fileName} · 采样 ${summary.sampleCount} 点 · " +
                        "Avg ${"%.1f".format(summary.avgFps)} | 1% Low ${"%.1f".format(summary.low1PercentFps)}"
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
