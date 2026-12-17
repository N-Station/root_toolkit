package com.N.toolkit.features.perf

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentPowerCurveBinding
import com.N.toolkit.features.appmanager.AppManagerHelper
import com.N.toolkit.features.global.ToolboxMonitorService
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
            val powers = PerfStatsHolder.powerHistory.value
            val temps = PerfStatsHolder.tempHistory.value
            val times = PerfStatsHolder.batteryTimestamps.value
            if (powers.isEmpty()) {
                Toast.makeText(requireContext(), "暂无数据", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val fileName = "power_temp_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.csv"
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            runCatching {
                val csv = buildString {
                    appendLine("time,power_w,temp_c")
                    powers.forEachIndexed { i, w ->
                        val tStr = times.getOrNull(i)?.let { fmt.format(Date(it)) } ?: i.toString()
                        val temp = temps.getOrNull(i) ?: 0f
                        appendLine("$tStr,$w,$temp")
                    }
                }
                AppManagerHelper.saveToDownloads(requireContext(), "RootToolkit/power_logs", fileName, "text/csv") {
                    it.write(csv.toByteArray())
                }
            }.onSuccess {
                Toast.makeText(requireContext(), "已导出: Download/RootToolkit/power_logs/$fileName", Toast.LENGTH_SHORT).show()
            }.onFailure { e ->
                ToolboxKit.logFeatureError("充放电曲线", e.message)
                Toast.makeText(requireContext(), "导出失败: ${e.message}", Toast.LENGTH_SHORT).show()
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
            combine(
                PerfStatsHolder.powerHistory,
                PerfStatsHolder.tempHistory,
                PerfStatsHolder.batteryTimestamps
            ) { powers, temps, times ->
                Triple(powers, temps, times)
            }.collect { (powers, temps, times) ->
                binding.chartPower.setData(powers, Color.parseColor("#0D652D"), " W", times)
                binding.chartTemp.setData(temps, Color.parseColor("#B3261E"), " ℃", times, minSpan = 2.0f, smooth = true)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
