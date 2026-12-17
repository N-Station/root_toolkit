package com.N.toolkit.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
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
import com.N.toolkit.features.scheduler.SchedulerEngine
import com.N.toolkit.features.scheduler.SchedulerFragment
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {
    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        ThemeManager.applyExpressiveTypography(binding.root)

        listOf(binding.cardPrivilege, binding.tileScheduler, binding.tileService)
            .forEach { SpringMotion.attachPressBounce(it, 0.965f) }

        binding.cardPrivilege.setOnClickListener {
            SpringMotion.haptic(it)
            startActivity(Intent(ctx, AuthActivity::class.java))
        }
        binding.tileScheduler.setOnClickListener {
            SpringMotion.haptic(it)
            if (PrivilegeManager.state.value.mode.level < PrivilegeMode.ROOT.level) {
                Toast.makeText(ctx, "需要 Root 权限", Toast.LENGTH_SHORT).show()
            } else {
                (activity as? MainActivity)?.openToolFragment(SchedulerFragment(), "系统调度")
            }
        }
        binding.tileService.setOnClickListener {
            SpringMotion.haptic(it)
            (activity as? MainActivity)?.openToolFragment(GlobalSettingsFragment(), "全局设置")
        }

        updateDeviceInfo("读取中...")
        viewLifecycleOwner.lifecycleScope.launch {
            updateDeviceInfo(ToolboxKit.getSelinuxStatus())
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PrivilegeManager.state.collect { state ->
                val authorized = state.mode != PrivilegeMode.NONE
                binding.tvPrivilegeMode.text = if (state.provider.isNotEmpty()) {
                    "${state.mode.label} · ${state.provider}"
                } else {
                    state.mode.label
                }
                binding.tvPrivilegeDetail.text = state.detail
                val bgAttr = if (authorized) com.google.android.material.R.attr.colorPrimaryContainer
                else com.google.android.material.R.attr.colorErrorContainer
                val fgAttr = if (authorized) com.google.android.material.R.attr.colorOnPrimaryContainer
                else com.google.android.material.R.attr.colorOnErrorContainer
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
            combine(ToolboxMonitorService.running, ToolboxMonitorService.silentNotifyEnabled) { r, n -> r to n }
                .collect { (running, notify) ->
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
        if (!hidden && _binding != null) refreshStaticSnapshot()
    }

    private fun refreshStaticSnapshot() {
        val ctx = context ?: return
        if (_binding == null) return
        val mode = SchedulerEngine.getLastAppliedMode(ctx)
        val builtIn = SchedulerEngine.isBuiltInEnabled(ctx)
        binding.tvTileScheduler.text = mode.label
        binding.tvTileSchedulerSub.text = if (builtIn) "内置调度：开" else "内置调度：关"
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
