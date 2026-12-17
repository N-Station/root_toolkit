package com.N.toolbox.features.global

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.PrivilegeMode
import com.N.toolbox.core.ThemeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentGlobalSettingsBinding
import com.N.toolbox.features.perf.OverlayConfig
import com.N.toolbox.features.perf.PerfOverlayService
import com.N.toolbox.features.perf.PerfStatsHolder
import com.N.toolbox.ui.SpringMotion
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
        ThemeManager.applyExpressiveTypography(binding.root)
        setupAppearanceSection(ctx)

        val cfg = PerfStatsHolder.loadConfig(ctx)
        suppressListeners = true
        binding.swShowFps.isChecked = cfg.showFps
        binding.swShowCpu.isChecked = cfg.showCpu
        binding.swShowGpu.isChecked = cfg.showGpu
        binding.swShowPower.isChecked = cfg.showPower
        binding.swSilentNotify.isChecked = ToolboxMonitorService.silentNotifyEnabled.value
        binding.swVpnDns.isChecked = ToolboxMonitorService.vpnDnsEnabled.value
        suppressListeners = false

        binding.swPerfOverlay.setOnCheckedChangeListener { v, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            SpringMotion.haptic(v)
            if (isChecked) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val granted = ToolboxKit.ensureOverlayPermission(ctx)
                    if (!granted) {
                        suppressListeners = true
                        binding.swPerfOverlay.isChecked = false
                        suppressListeners = false
                        Toast.makeText(ctx, "请允许悬浮窗权限", Toast.LENGTH_SHORT).show()
                    } else {
                        ContextCompat.startForegroundService(
                            ctx,
                            Intent(ctx, PerfOverlayService::class.java).putExtra(PerfOverlayService.EXTRA_FPS_ONLY, false)
                        )
                    }
                }
            } else {
                ctx.stopService(Intent(ctx, PerfOverlayService::class.java))
            }
        }

        val metricListener = { v: View, _: Boolean ->
            if (!suppressListeners) {
                SpringMotion.haptic(v)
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

        binding.swSilentNotify.setOnCheckedChangeListener { v, isChecked ->
            if (!suppressListeners) {
                SpringMotion.haptic(v)
                ToolboxMonitorService.setSilentNotifyEnabled(ctx, isChecked)
            }
        }

        binding.swVpnDns.setOnCheckedChangeListener { v, isChecked ->
            if (suppressListeners) return@setOnCheckedChangeListener
            SpringMotion.haptic(v)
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

    private fun setupAppearanceSection(ctx: Context) {
        val dynamicAvail = ThemeManager.isDynamicColorAvailable()
        val dynamicOn = ThemeManager.isDynamicColorEnabled(ctx) && dynamicAvail
        binding.swDynamicColor.isEnabled = dynamicAvail
        binding.swDynamicColor.isChecked = dynamicOn
        binding.paletteRow.visibility = if (dynamicOn) View.GONE else View.VISIBLE

        binding.swDynamicColor.setOnCheckedChangeListener { v, isChecked ->
            SpringMotion.haptic(v)
            ThemeManager.setDynamicColorEnabled(ctx, isChecked)
            activity?.recreate()
        }

        binding.swHapticFeedback.isChecked = ThemeManager.isHapticEnabled(ctx)
        binding.swHapticFeedback.setOnCheckedChangeListener { v, isChecked ->
            ThemeManager.setHapticEnabled(ctx, isChecked)
            if (isChecked) SpringMotion.haptic(v)
        }

        val initialNightIdx = when (ThemeManager.getNightModeSetting(ctx)) {
            ThemeManager.NIGHT_LIGHT -> 1
            ThemeManager.NIGHT_DARK -> 2
            else -> 0
        }
        binding.segNightMode.setTabs(
            labels = listOf("跟随系统", "浅色", "深色"),
            initialIndex = initialNightIdx
        ) { idx ->
            val newMode = when (idx) {
                1 -> ThemeManager.NIGHT_LIGHT
                2 -> ThemeManager.NIGHT_DARK
                else -> ThemeManager.NIGHT_FOLLOW_SYSTEM
            }
            if (newMode != ThemeManager.getNightModeSetting(ctx)) {
                ThemeManager.setNightModeSetting(ctx, newMode)
            }
        }

        val selectedPalette = ThemeManager.getPaletteIndex(ctx)
        binding.paletteRow.removeAllViews()
        val sizePx = dp(34)
        ThemeManager.palettes.forEach { option ->
            val wrap = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, sizePx, 1f)
                isClickable = true
                isFocusable = true
            }
            val dot = View(ctx).apply {
                val lp = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
                layoutParams = lp
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(option.seedColor)
                    if (option.index == selectedPalette) {
                        setStroke(
                            dp(3),
                            ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
                        )
                    }
                }
            }
            wrap.addView(dot)
            if (option.index == selectedPalette) {
                val check = TextView(ctx).apply {
                    text = "✓"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
                }
                wrap.addView(check)
            }
            SpringMotion.attachPressBounce(wrap, 0.88f)
            wrap.setOnClickListener { v ->
                SpringMotion.haptic(v)
                if (option.index != ThemeManager.getPaletteIndex(ctx)) {
                    ThemeManager.setPaletteIndex(ctx, option.index)
                    activity?.recreate()
                }
            }
            binding.paletteRow.addView(wrap)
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

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
