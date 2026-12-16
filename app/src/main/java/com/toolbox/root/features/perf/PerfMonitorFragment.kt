package com.toolbox.root.features.perf

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.toolbox.root.databinding.FragmentPerfMonitorBinding
import kotlinx.coroutines.launch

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
            if (!Settings.canDrawOverlays(requireContext())) {
                Toast.makeText(requireContext(), "请先授予悬浮窗权限", Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${requireContext().packageName}")
                    )
                )
                return@setOnClickListener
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

        binding.btnToggleRecord.setOnClickListener {
            if (!PerfStatsHolder.overlayRunning.value) {
                Toast.makeText(requireContext(), "请先开启性能浮窗", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val intent = Intent(requireContext(), PerfOverlayService::class.java).apply {
                action = PerfOverlayService.ACTION_TOGGLE_RECORD
            }
            requireContext().startService(intent)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.overlayRunning.collect { running ->
                binding.btnToggleOverlay.text = if (running) "关闭性能浮窗" else "开启性能浮窗"
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.isRecording.collect { rec ->
                binding.btnToggleRecord.text = if (rec) "停止帧率录制并导出 CSV" else "开始录制帧率"
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.lastSummary.collect { summary ->
                binding.tvFpsSummary.text = if (summary == null) {
                    "暂无录制记录（CSV 将保存至 Download/RootToolbox/fps_logs/）"
                } else {
                    buildString {
                        appendLine("最近录制: ${summary.fileName}")
                        appendLine("采样点数: ${summary.sampleCount}")
                        appendLine("平均 FPS: ${"%.1f".format(summary.avgFps)} | 1% Low: ${"%.1f".format(summary.low1PercentFps)}")
                        append("最低 / 最高: ${"%.1f".format(summary.minFps)} / ${"%.1f".format(summary.maxFps)}")
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
