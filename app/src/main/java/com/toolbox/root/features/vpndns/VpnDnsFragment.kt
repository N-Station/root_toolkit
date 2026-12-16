package com.toolbox.root.features.vpndns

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
import com.toolbox.root.databinding.FragmentVpnDnsBinding
import kotlinx.coroutines.launch

class VpnDnsFragment : Fragment() {
    private var _binding: FragmentVpnDnsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentVpnDnsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val prefs = requireContext().getSharedPreferences(VpnDnsService.PREFS_NAME, Context.MODE_PRIVATE)
        val savedMode = prefs.getString(VpnDnsService.KEY_RESTORE_MODE, "opportunistic") ?: "opportunistic"
        val savedHost = prefs.getString(VpnDnsService.KEY_RESTORE_HOST, "dns.alidns.com") ?: "dns.alidns.com"

        binding.etDnsHost.setText(savedHost)
        if (savedMode == "hostname") {
            binding.rbHostname.isChecked = true
        } else {
            binding.rbAuto.isChecked = true
        }

        binding.btnSaveConfig.setOnClickListener {
            val mode = if (binding.rbHostname.isChecked) "hostname" else "opportunistic"
            val host = binding.etDnsHost.text.toString().trim()
            if (mode == "hostname" && host.isEmpty()) {
                Toast.makeText(requireContext(), "请输入 DoT 主机名", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.edit()
                .putString(VpnDnsService.KEY_RESTORE_MODE, mode)
                .putString(VpnDnsService.KEY_RESTORE_HOST, host)
                .apply()
            Toast.makeText(requireContext(), "恢复策略已保存", Toast.LENGTH_SHORT).show()
        }

        binding.btnToggleService.setOnClickListener {
            if (VpnDnsService.running.value) {
                requireContext().stopService(Intent(requireContext(), VpnDnsService::class.java))
            } else {
                ContextCompat.startForegroundService(
                    requireContext(),
                    Intent(requireContext(), VpnDnsService::class.java)
                )
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            VpnDnsService.running.collect { running ->
                binding.btnToggleService.text = if (running) "停止 VPN 联动监听" else "启动 VPN 联动监听"
                refreshDnsStatus()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            VpnDnsService.vpnConnected.collect {
                refreshDnsStatus()
            }
        }
    }

    private fun refreshDnsStatus() {
        viewLifecycleOwner.lifecycleScope.launch {
            val mode = PrivilegeManager.exec("settings get global private_dns_mode", log = false).output.ifBlank { "未知" }
            val host = PrivilegeManager.exec("settings get global private_dns_specifier", log = false).output
            val vpnStr = if (VpnDnsService.vpnConnected.value) "已连接" else "未连接"
            val svcStr = if (VpnDnsService.running.value) "监听中" else "未启动"
            binding.tvVpnDnsStatus.text = "服务状态: $svcStr\nVPN 状态: $vpnStr\n当前私人 DNS: $mode ${if (host.isNotBlank() && host != "null") "($host)" else ""}"
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
