package com.N.toolbox.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolbox.BuildConfig
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentHomeBinding
import kotlinx.coroutines.launch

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
        updateDeviceInfo("读取中...")
        viewLifecycleOwner.lifecycleScope.launch {
            val selinux = ToolboxKit.getSelinuxStatus()
            updateDeviceInfo(selinux)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PrivilegeManager.state.collect { state ->
                binding.tvPrivilegeDetail.text = "当前权限: ${state.mode.label}\n${state.detail}"
            }
        }

        binding.btnOpenAuth.setOnClickListener {
            startActivity(Intent(requireContext(), AuthActivity::class.java))
        }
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

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
