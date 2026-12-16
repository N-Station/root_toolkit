package com.toolbox.root.features.perf

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.toolbox.root.databinding.FragmentPowerCurveBinding
import com.toolbox.root.features.appmanager.AppManagerHelper
import com.toolbox.root.features.global.ToolboxMonitorService
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PowerCurveFragment : Fragment() {
    private var _binding: FragmentPowerCurveBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPowerCurveBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.btnExportPowerCsv.setOnClickListener {
            val samples = PerfStatsHolder.powerHistory.value
            if (samples.isEmpty()) {
                Toast.makeText(requireContext(), "暂无数据", Toast.LENGTH_SHORT).show()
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
            combine(
                ToolboxMonitorService.latestTempC,
                ToolboxMonitorService.latestPowerW
            ) { tempC, powerW ->
                String.format(Locale.US, "温度：%.1f ℃ · 功率：%.2f W", tempC, powerW)
            }.collect { text ->
                binding.tvPowerLive.text = text
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.powerHistory.collect { samples ->
                binding.chartPower.setData(samples, Color.parseColor("#0D652D"), " W")
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
