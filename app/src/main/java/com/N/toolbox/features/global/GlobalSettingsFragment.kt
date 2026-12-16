package com.N.toolbox.features.global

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
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.PrivilegeMode
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentGlobalSettingsBinding
import com.N.toolbox.features.perf.OverlayConfig
import com.N.toolbox.features.perf.PerfOverlayService
import com.N.toolbox.features.perf.PerfStatsHolder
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
        binding.swSilentNotify.isChecked = ToolboxMonitorService.silentNotifyEnabled.value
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
                        Toast.makeText(ctx, "请允许悬浮窗权限", Toast.LENGTH_SHORT).show()
                    } else {
                        ContextCompat.startForegroundService(ctx, Intent(ctx, PerfOverlayService::class.java).putExtra(PerfOverlayService.EXTRA_FPS_ONLY, false))
                    }
                }
            } else {
                ctx.stopService(Intent(ctx, PerfOverlayService::class.java))
            }
        }

        val metricListener = { _: View, _: Boolean ->
            if (!suppressListeners) {
                PerfStatsHolder.updateConfig(
                    ctx,
                    OverlayConfig(
                        showFps = binding.swShowFps.isChecked,
                        showCpu = binding.swShowCpu.isChecked,
                        showGpu = binding.swShowGpu.isChecked,
                        showPower = binding.swShowPower.isChecked
                    )
                )
            }
        }
        binding.swShowFps.setOnCheckedChangeListener(metricListener)
        binding.swShowCpu.setOnCheckedChangeListener(metricListener)
        binding.swShowGpu.setOnCheckedChangeListener(metricListener)
        binding.swShowPower.setOnCheckedChangeListener(metricListener)

        binding.swSilentNotify.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressListeners) {
                ToolboxMonitorService.setSilentNotifyEnabled(ctx, isChecked)
            }
        }

        binding.swVpnDns.setOnCheckedChangeListener { _, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            if (isChecked && PrivilegeManager.state.value.mode.level < PrivilegeMode.ADB.level) {
                suppressListeners = true
                binding.swVpnDns.isChecked = false
                suppressListeners = false
                Toast.makeText(ctx, "需要 ADB 或更高权限", Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            if (isChecked) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val (mode, host) = ToolboxMonitorService.captureCurrentPrivateDns(ctx)
                    ToolboxMonitorService.setVpnDnsEnabled(ctx, true)
                    updateVpnStatusText(ctx, ToolboxMonitorService.vpnConnected.value, true, mode, host)
                }
            } else {
                ToolboxMonitorService.setVpnDnsEnabled(ctx, false)
            }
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
                ToolboxMonitorService.silentNotifyEnabled,
                ToolboxMonitorService.latestTempC,
                ToolboxMonitorService.latestPowerW
            ) { running, notifyOn, tempC, powerW ->
                val stateLabel = when {
                    !running -> "未运行"
                    notifyOn -> "已开启"
                    else -> "已关闭"
                }
                val powerLabel = String.format(Locale.US, "%.2f W", powerW)
                val tempLabel = String.format(Locale.US, "%.1f ℃", tempC)
                "状态：$stateLabel · 温度：$tempLabel · 功率：$powerLabel"
            }.collect { text ->
                binding.tvSilentMonitorStatus.text = text
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(
                ToolboxMonitorService.vpnConnected,
                ToolboxMonitorService.vpnDnsEnabled
            ) { connected, enabled ->
                connected to enabled
            }.collect { (connected, enabled) ->
                val prefs = ctx.getSharedPreferences(ToolboxMonitorService.PREFS_NAME, Context.MODE_PRIVATE)
                val savedMode = prefs.getString(ToolboxMonitorService.KEY_SAVED_DNS_MODE, "未记录") ?: "未记录"
                val savedHost = prefs.getString(ToolboxMonitorService.KEY_SAVED_DNS_HOST, "") ?: ""
                updateVpnStatusText(ctx, connected, enabled, savedMode, savedHost)
            }
        }
    }

    private fun updateVpnStatusText(
        ctx: Context,
        connected: Boolean,
        enabled: Boolean,
        savedMode: String,
        savedHost: String
    ) {
        val savedText = if (savedMode == "hostname" && savedHost.isNotBlank()) "$savedMode ($savedHost)" else savedMode
        binding.tvVpnDnsStatus.text = "VPN：${if (connected) "已连接" else "未连接"} · 已记录：$savedText"
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
