package com.N.toolbox.features.network

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentNetworkToolsBinding
import com.N.toolbox.ui.AuthActivity
import kotlinx.coroutines.launch

class NetworkToolsFragment : Fragment() {
    private var _binding: FragmentNetworkToolsBinding? = null
    private val binding get() = _binding!!

    private val ntpPresets = listOf(
        "time.cloudflare.com",
        "pool.ntp.org",
        "time.google.com",
        "ntp.f.miui.com"
    )

    private val captivePresets = listOf(
        "https://cp.cloudflare.com/generate_204",
        "https://www.v2ex.com/generate_204",
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://connect.rom.miui.com/generate_204"
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNetworkToolsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.etNtpServer.setAdapter(
            ArrayAdapter(requireContext(), android.R.layout.simple_dropdown_item_1line, ntpPresets)
        )
        binding.etNtpServer.setText(ntpPresets.first(), false)

        binding.etCaptiveUrl.setAdapter(
            ArrayAdapter(requireContext(), android.R.layout.simple_dropdown_item_1line, captivePresets)
        )
        binding.etCaptiveUrl.setText(captivePresets.first(), false)

        refreshCurrentSettings()

        binding.btnNtpReset.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val ok = ToolboxKit.putGlobalSetting(requireContext(), "ntp_server", "") ||
                    PrivilegeManager.exec("settings delete global ntp_server").success
                handleSettingResult(ok, "已恢复默认 NTP")
            }
        }
        binding.btnNtpApply.setOnClickListener {
            val host = binding.etNtpServer.text.toString().trim()
            if (host.isNotEmpty()) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val ok = ToolboxKit.putGlobalSetting(requireContext(), "ntp_server", host)
                    handleSettingResult(ok, "NTP 已设为 $host")
                }
            } else {
                toast("请输入 NTP 地址")
            }
        }

        binding.btnCaptiveDisable.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val ok = ToolboxKit.putGlobalSetting(requireContext(), "captive_portal_mode", "0")
                handleSettingResult(ok, "已关闭网络检测")
            }
        }
        binding.btnCaptiveApply.setOnClickListener {
            val httpsUrl = binding.etCaptiveUrl.text.toString().trim()
            if (httpsUrl.isEmpty()) {
                toast("请输入检测地址")
                return@setOnClickListener
            }
            val httpUrl = httpsUrl.replaceFirst("https://", "http://")
            viewLifecycleOwner.lifecycleScope.launch {
                val ctx = requireContext()
                val ok = ToolboxKit.putGlobalSetting(ctx, "captive_portal_mode", "1") &&
                    ToolboxKit.putGlobalSetting(ctx, "captive_portal_http_url", httpUrl) &&
                    ToolboxKit.putGlobalSetting(ctx, "captive_portal_https_url", httpsUrl)
                handleSettingResult(ok, "网络检测服务器已更新")
            }
        }
    }

    private fun handleSettingResult(ok: Boolean, successMsg: String) {
        if (ok) {
            toast(successMsg)
            refreshCurrentSettings()
        } else {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("缺少 WRITE_SECURE_SETTINGS 权限")
                .setMessage("自动授权失败，请前往授权页执行 ADB 命令：\nadb shell pm grant ${requireContext().packageName} android.permission.WRITE_SECURE_SETTINGS")
                .setPositiveButton("前往授权") { _, _ ->
                    startActivity(Intent(requireContext(), AuthActivity::class.java))
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun refreshCurrentSettings() {
        viewLifecycleOwner.lifecycleScope.launch {
            val ctx = requireContext()
            val ntp = ToolboxKit.readGlobalSetting(ctx, "ntp_server").ifBlank { "默认" }
            val mode = ToolboxKit.readGlobalSetting(ctx, "captive_portal_mode").ifBlank { "1" }
            val url = ToolboxKit.readGlobalSetting(ctx, "captive_portal_https_url").ifBlank { "默认" }
            binding.tvNetworkStatus.text = "NTP: $ntp\nMode: $mode\nURL: $url"
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
