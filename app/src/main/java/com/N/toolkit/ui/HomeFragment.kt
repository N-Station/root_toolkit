package com.N.toolkit.ui

import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolkit.BuildConfig
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.PrivilegeMode
import com.N.toolkit.core.ThemeManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentHomeBinding
import com.N.toolkit.features.global.GlobalSettingsFragment
import com.N.toolkit.features.global.ToolboxMonitorService
import com.N.toolkit.features.perf.PerfOverlayService
import com.N.toolkit.features.perf.PerfStatsHolder
import com.N.toolkit.features.power.BatteryCenterFragment
import com.N.toolkit.features.scheduler.SchedulerEngine
import com.N.toolkit.features.scheduler.SchedulerFragment
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

class HomeFragment : Fragment() {
    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        ThemeManager.applyExpressiveTypography(binding.root)

        listOf(
            binding.cardPrivilege,
            binding.tileBattery,
            binding.tileScheduler,
            binding.tileFpsOverlay,
            binding.tileService
        ).forEach { SpringMotion.attachPressBounce(it, 0.965f) }

        binding.cardPrivilege.setOnClickListener {
            SpringMotion.haptic(it)
            startActivity(Intent(ctx, AuthActivity::class.java))
        }
        binding.tileBattery.setOnClickListener {
            SpringMotion.haptic(it)
            (activity as? MainActivity)?.openToolFragment(BatteryCenterFragment(), "电池与功耗")
        }
        binding.tileScheduler.setOnClickListener {
            SpringMotion.haptic(it)
            if (PrivilegeManager.state.value.mode.level < PrivilegeMode.ROOT.level) {
                Toast.makeText(ctx, "需要 Root 权限", Toast.LENGTH_SHORT).show()
            } else {
                (activity as? MainActivity)?.openToolFragment(SchedulerFragment(), "系统调度")
            }
        }
        binding.tileFpsOverlay.setOnClickListener { v ->
            SpringMotion.haptic(v)
            if (PerfStatsHolder.overlayRunning.value) {
                ctx.stopService(Intent(ctx, PerfOverlayService::class.java))
            } else {
                viewLifecycleOwner.lifecycleScope.launch {
                    val granted = ToolboxKit.ensureOverlayPermission(ctx)
                    if (!granted) {
                        Toast.makeText(ctx, "请允许悬浮窗权限", Toast.LENGTH_SHORT).show()
                    } else {
                        ContextCompat.startForegroundService(
                            ctx,
                            Intent(ctx, PerfOverlayService::class.java)
                                .putExtra(PerfOverlayService.EXTRA_FPS_ONLY, false)
                        )
                    }
                }
            }
        }
        binding.tileService.setOnClickListener {
            SpringMotion.haptic(it)
            (activity as? MainActivity)?.openToolFragment(GlobalSettingsFragment(), "全局设置")
        }

        updateDeviceInfo("读取中...")
        viewLifecycleOwner.lifecycleScope.launch {
            val selinux = ToolboxKit.getSelinuxStatus()
            updateDeviceInfo(selinux)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PrivilegeManager.state.collect { state ->
                val authorized = state.mode != PrivilegeMode.NONE
                val title = if (state.provider.isNotEmpty()) {
                    "${state.mode.label} · ${state.provider}"
                } else {
                    state.mode.label
                }
                binding.tvPrivilegeMode.text = title
                binding.tvPrivilegeDetail.text = state.detail
                val bgAttr = if (authorized) {
                    com.google.android.material.R.attr.colorPrimaryContainer
                } else {
                    com.google.android.material.R.attr.colorErrorContainer
                }
                val fgAttr = if (authorized) {
                    com.google.android.material.R.attr.colorOnPrimaryContainer
                } else {
                    com.google.android.material.R.attr.colorOnErrorContainer
                }
                binding.tvAuthAction.text = if (authorized) "已授权" else "去授权"
                binding.tvAuthAction.setTextColor(ThemeManager.resolveColor(ctx, fgAttr))
                binding.tvAuthAction.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(99)
                    setColor(ThemeManager.resolveColor(ctx, bgAttr))
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PerfStatsHolder.overlayRunning.collect { running ->
                binding.tvTileFps.text = if (running) "运行中" else "已关闭"
                binding.tvTileFps.setTextColor(
                    ThemeManager.resolveColor(
                        ctx,
                        if (running) com.google.android.material.R.attr.colorPrimary
                        else com.google.android.material.R.attr.colorOnSurface
                    )
                )
                binding.tvTileFpsSub.text = if (running) "点击关闭浮窗" else "点击快捷开启"
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(
                ToolboxMonitorService.running,
                ToolboxMonitorService.silentNotifyEnabled
            ) { running, notify -> running to notify }.collect { (running, notify) ->
                binding.tvTileService.text = if (running) "运行中" else "未运行"
                binding.tvTileServiceSub.text = if (notify) "静音通知：开" else "静音通知：关"
            }
        }

        refreshStaticSnapshot()
    }

    override fun onResume() {
        super.onResume()
        refreshStaticSnapshot()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            refreshStaticSnapshot()
        }
    }

    /** 仅在可见/恢复时按需读取一次系统粘性广播与本地偏好缓存，不启动任何定时器 */
    private fun refreshStaticSnapshot() {
        val ctx = context ?: return
        if (_binding == null) return

        val batt = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (batt != null) {
            val level = batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batt.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val pct = if (level >= 0) (level * 100 / scale) else -1
            val tempC = batt.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
            val status = batt.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val stateStr = when (status) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "充电中"
                BatteryManager.BATTERY_STATUS_FULL -> "已充满"
                else -> "放电中"
            }
            binding.tvTileBattery.text = if (pct >= 0) {
                String.format(Locale.US, "%d%% · %.1f℃", pct, tempC)
            } else {
                String.format(Locale.US, "--%% · %.1f℃", tempC)
            }
            binding.tvTileBatterySub.text = stateStr
        }

        val mode = SchedulerEngine.getLastAppliedMode(ctx)
        val builtIn = SchedulerEngine.isBuiltInEnabled(ctx)
        binding.tvTileScheduler.text = mode.label
        binding.tvTileSchedulerSub.text = if (builtIn) "内置调度已开" else "点击调整模式"
    }

    private fun updateDeviceInfo(selinux: String) {
        if (_binding == null) return
        binding.tvDeviceInfo.text = buildString {
            appendLine("版本: v${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_COMMIT_SHORT})")
            appendLine("型号: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("SELinux: $selinux")
            appendLine("架构: ${Build.SUPPORTED_ABIS.joinToString()}")
            append("安全补丁: ${Build.VERSION.SECURITY_PATCH}")
        }
    }

    private fun dp(value: Int): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics)

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
