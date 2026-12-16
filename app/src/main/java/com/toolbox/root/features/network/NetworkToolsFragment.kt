package com.toolbox.root.features.network

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.databinding.FragmentNetworkToolsBinding
import kotlinx.coroutines.launch

class NetworkToolsFragment : Fragment() {
    private var _binding: FragmentNetworkToolsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNetworkToolsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        refreshCurrentSettings()

        // NTP 预设
        binding.btnNtpAliyun.setOnClickListener { applyNtp("ntp.aliyun.com") }
        binding.btnNtpTencent.setOnClickListener { applyNtp("ntp.tencent.com") }
        binding.btnNtpReset.setOnClickListener {
            runCmd("settings delete global ntp_server", "已恢复默认 NTP")
        }
        binding.btnNtpApply.setOnClickListener {
            val host = binding.etNtpServer.text.toString().trim()
            if (host.isNotEmpty()) applyNtp(host) else toast("请输入 NTP 服务器地址")
        }

        // 去感叹号 (Captive Portal)
        binding.btnCaptiveMiui.setOnClickListener {
            applyCaptive(
                mode = 1,
                httpUrl = "http://connect.rom.miui.com/generate_204",
                httpsUrl = "https://connect.rom.miui.com/generate_204"
            )
        }
        binding.btnCaptiveHarmony.setOnClickListener {
            applyCaptive(
                mode = 1,
                httpUrl = "http://connectivitycheck.platform.hicloud.com/generate_204",
                httpsUrl = "https://connectivitycheck.platform.hicloud.com/generate_204"
            )
        }
        binding.btnCaptiveDisable.setOnClickListener {
            runCmd("settings put global captive_portal_mode 0", "已关闭网络检测 (彻底去感叹号)")
        }
        binding.btnCaptiveApply.setOnClickListener {
            val httpsUrl = binding.etCaptiveUrl.text.toString().trim()
            if (httpsUrl.isEmpty()) {
                toast("请输入检测地址")
                return@setOnClickListener
            }
            val httpUrl = httpsUrl.replaceFirst("https://", "http://")
            applyCaptive(1, httpUrl, httpsUrl)
        }
    }

    private fun applyNtp(host: String) {
        binding.etNtpServer.setText(host)
        runCmd("settings put global ntp_server $host", "NTP 已设置为 $host")
    }

    private fun applyCaptive(mode: Int, httpUrl: String, httpsUrl: String) {
        binding.etCaptiveUrl.setText(httpsUrl)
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
