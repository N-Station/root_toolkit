package com.N.toolbox.features.perf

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
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentPerfMonitorBinding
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
            viewLifecycleOwner.lifecycleScope.launch {
                val granted = ToolboxKit.ensureOverlayPermission(requireContext())
                if (!granted) {
                    Toast.makeText(requireContext(), "请允许悬浮窗权限", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (PerfStatsHolder.overlayRunning.value) {
                    requireContext().stopService(Intent(requireContext(), PerfOverlayService::class.java))
                } else {
                    val intent = Intent(requireContext(), PerfOverlayService::class.java).apply {
                        putExtra(PerfOverlayService.EXTRA_FPS_ONLY, true)
                    }
                    ContextCompat.startForegroundService(requireContext(), intent)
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
            PerfStatsHolder.lastSummary.collect { summary ->
                if (summary != null) {
                    binding.tvRecordSummary.text =
                        "样本：${summary.sampleCount} · 平均：${"%.1f".format(summary.avgFps)} FPS\n" +
                        "最低：${"%.1f".format(summary.minFps)} · 1% Low：${"%.1f".format(summary.low1PercentFps)}\n" +
                        "CSV：Download/RootToolbox/fps_logs/${summary.fileName}"
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
