package com.toolbox.root.features.global

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.core.PrivilegeMode
import com.toolbox.root.core.ToolboxKit
import com.toolbox.root.databinding.FragmentGlobalSettingsBinding
import com.toolbox.root.features.perf.OverlayConfig
import com.toolbox.root.features.perf.PerfOverlayService
import com.toolbox.root.features.perf.PerfStatsHolder
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

class GlobalSettingsFragment : Fragment() {
    private var _binding: FragmentGlobalSettingsBinding? = null
    private val binding get() = _binding!!
    private var suppressListeners = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentGlobalSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        val cfg = PerfStatsHolder.loadConfig(ctx)
        suppressListeners = true
        binding.swShowFps.isChecked = cfg.showFps
        binding.swShowCpu.isChecked = cfg.showCpu
        binding.swShowGpu.isChecked = cfg.showGpu
        binding.swShowPower.isChecked = cfg.showPower
        binding.swVpnDns.isChecked = ToolboxMonitorService.vpnDnsEnabled.value
        suppressListeners = false

        binding.swPerfOverlay.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (isChecked) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val granted = ToolboxKit.ensureOverlayPermission(ctx)
                    if (!granted) {
                        suppressListeners = true
                        binding.swPerfOverlay.isChecked = false
                        suppressListeners = false
                        Toast.makeText(ctx, "请允许悬浮窗权限后再开启", Toast.LENGTH_SHORT).show()
                    } else {
                        ContextCompat.startForegroundService(ctx, Intent(ctx, PerfOverlayService::class.java))
                    }
                }
            } else {
                ctx.stopService(Intent(ctx, PerfOverlayService::class.java))
            }
        }

        val metricListener = { _: View, _: Boolean ->
            if (!suppressListeners) {
                val updated = OverlayConfig(
                    showFps = binding.swShowFps.isChecked,
                    showCpu = binding.swShowCpu.isChecked,
                    showGpu = binding.swShowGpu.isChecked,
                    showPower = binding.swShowPower.isChecked
                )
                PerfStatsHolder.updateConfig(ctx, updated)
            }
        }
        binding.swShowFps.setOnCheckedChangeListener(metricListener)
        binding.swShowCpu.setOnCheckedChangeListener(metricListener)
        binding.swShowGpu.setOnCheckedChangeListener(metricListener)
        binding.swShowPower.setOnCheckedChangeListener(metricListener)

        binding.swVpnDns.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (isChecked && PrivilegeManager.state.value.mode.level < PrivilegeMode.ADB.level) {
                suppressListeners = true
                binding.swVpnDns.isChecked = false
                suppressListeners = false
                Toast.makeText(ctx, "需要 ADB (WRITE_SECURE_SETTINGS) 或更高权限", Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            ToolboxMonitorService.setVpnDnsEnabled(ctx, isChecked)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.overlayRunning.collect { running ->
                suppressListeners = true
                binding.swPerfOverlay.isChecked = running
                suppressListeners = false
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(
                ToolboxMonitorService.running,
                ToolboxMonitorService.latestTempC,
                ToolboxMonitorService.latestPowerW
            ) { running, tempC, powerW ->
                val stateLabel = if (running) "运行中" else "未启动"
                val powerLabel = String.format(Locale.US, "%.2f W", powerW)
                val tempLabel = String.format(Locale.US, "%.1f ℃", tempC)
                "后台静音通知：$stateLabel\n当前电池温度：$tempLabel · 实时功率：$powerLabel"
            }.collect { text ->
                binding.tvSilentMonitorStatus.text = text
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(
                ToolboxMonitorService.vpnConnected,
                ToolboxMonitorService.vpnDnsEnabled
            ) { connected, enabled ->
                val prefs = ctx.getSharedPreferences(ToolboxMonitorService.PREFS_NAME, Context.MODE_PRIVATE)
                val savedMode = prefs.getString(ToolboxMonitorService.KEY_SAVED_DNS_MODE, "未保存") ?: "未保存"
                val savedHost = prefs.getString(ToolboxMonitorService.KEY_SAVED_DNS_HOST, "") ?: ""
                val savedText = if (savedMode == "hostname" && savedHost.isNotBlank()) "$savedMode ($savedHost)" else savedMode
                "联动状态：${if (enabled) "已启用" else "已关闭"} · VPN：${if (connected) "已连接" else "未连接"}\n已保存原系统私人 DNS：$savedText"
            }.collect { text ->
                binding.tvVpnDnsStatus.text = text
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
