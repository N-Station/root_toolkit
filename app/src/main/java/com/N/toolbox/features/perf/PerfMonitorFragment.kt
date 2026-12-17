package com.N.toolbox.features.perf

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolbox.core.ThemeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentPerfMonitorBinding
import com.N.toolbox.ui.SpringMotion
import kotlinx.coroutines.launch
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
        ThemeManager.applyExpressiveTypography(binding.root)
        listOf(binding.tvFpsCurrent, binding.tvFpsAvg, binding.tvFpsLow1, binding.tvRecordSummary)
            .forEach { ThemeManager.styleTextView(it, tabularNumbers = true) }

        SpringMotion.attachPressSquish(binding.btnToggleOverlay)
        SpringMotion.attachPressSquish(binding.btnToggleRecord)

        binding.btnToggleOverlay.setOnClickListener { v ->
            SpringMotion.haptic(v)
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

        binding.btnToggleRecord.setOnClickListener { v ->
            SpringMotion.haptic(v)
            if (!PerfStatsHolder.overlayRunning.value) {
                Toast.makeText(requireContext(), "请先开启浮窗", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val intent = Intent(requireContext(), PerfOverlayService::class.java).apply {
                action = PerfOverlayService.ACTION_TOGGLE_RECORD
            }
            requireContext().startService(intent)
        }

        val accentColor = ThemeManager.resolveColor(
            requireContext(),
            androidx.appcompat.R.attr.colorPrimary,
            0xFF1A62D6.toInt()
        )

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.overlayRunning.collect { running ->
                binding.btnToggleOverlay.text = if (running) "关闭浮窗" else "开启浮窗"
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.isRecording.collect { rec ->
                binding.btnToggleRecord.text = if (rec) "停止并导出" else "开始录帧"
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.fpsHistory.collect { samples ->
                binding.chartFps.setData(samples, accentColor, " FPS", minSpan = 10f, smooth = true)
                if (samples.isEmpty()) {
                    binding.tvFpsCurrent.text = "--"
                    binding.tvFpsAvg.text = "--"
                    binding.tvFpsLow1.text = "--"
                } else {
                    val cur = samples.last()
                    val avg = samples.average().toFloat()
                    val sorted = samples.sorted()
                    val lowCount = (sorted.size * 0.01f).toInt().coerceAtLeast(1)
                    val low1 = sorted.take(lowCount).average().toFloat()
                    binding.tvFpsCurrent.text = String.format(Locale.US, "%.1f", cur)
                    binding.tvFpsAvg.text = String.format(Locale.US, "%.1f", avg)
                    binding.tvFpsLow1.text = String.format(Locale.US, "%.1f", low1)
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.lastSummary.collect { summary ->
                if (summary != null) {
                    binding.tvRecordSummary.gravity = Gravity.START
                    binding.tvRecordSummary.setPadding(0, 4, 0, 4)
                    binding.tvRecordSummary.text = String.format(
                        Locale.US,
                        "样本 %d 帧 · 平均 %.1f FPS · 最低 %.1f / 最高 %.1f FPS\n导出路径：Download/RootToolbox/fps_logs/%s",
                        summary.sampleCount,
                        summary.avgFps,
                        summary.minFps,
                        summary.maxFps,
                        summary.fileName
                    )
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
