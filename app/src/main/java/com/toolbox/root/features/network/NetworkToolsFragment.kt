package com.toolbox.root.features.network

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.databinding.FragmentNetworkToolsBinding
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
        "https://dns.quad9.net",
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
            runCmd("settings delete global ntp_server", "已恢复系统默认 NTP")
        }
        binding.btnNtpApply.setOnClickListener {
            val host = binding.etNtpServer.text.toString().trim()
            if (host.isNotEmpty()) applyNtp(host) else toast("请输入或选择 NTP 服务器地址")
        }

        binding.btnCaptiveDisable.setOnClickListener {
            runCmd("settings put global captive_portal_mode 0", "已关闭网络检测")
        }
        binding.btnCaptiveApply.setOnClickListener {
            val httpsUrl = binding.etCaptiveUrl.text.toString().trim()
            if (httpsUrl.isEmpty()) {
                toast("请输入或选择网络检测地址")
                return@setOnClickListener
            }
            val httpUrl = httpsUrl.replaceFirst("https://", "http://")
            applyCaptive(1, httpUrl, httpsUrl)
        }
    }

    private fun applyNtp(host: String) {
        runCmd("settings put global ntp_server $host", "NTP 已设置为 $host")
    }

    private fun applyCaptive(mode: Int, httpUrl: String, httpsUrl: String) {
        val cmd = "settings put global captive_portal_mode $mode && " +
            "settings put global captive_portal_http_url $httpUrl && " +
            "settings put global captive_portal_https_url $httpsUrl"
        runCmd(cmd, "网络检测服务器已更新")
    }

    private fun runCmd(cmd: String, successMsg: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = PrivilegeManager.exec(cmd)
            toast(if (res.success) successMsg else "失败: ${res.output}")
            if (res.success) refreshCurrentSettings()
        }
    }

    private fun refreshCurrentSettings() {
        viewLifecycleOwner.lifecycleScope.launch {
            val ntp = PrivilegeManager.exec("settings get global ntp_server", log = false).output.ifBlank { "系统默认" }
            val mode = PrivilegeManager.exec("settings get global captive_portal_mode", log = false).output.ifBlank { "1" }
            val url = PrivilegeManager.exec("settings get global captive_portal_https_url", log = false).output.ifBlank { "系统默认" }
            binding.tvNetworkStatus.text = "当前 NTP: $ntp\nCaptive Mode: $mode\n检测地址: $url"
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
