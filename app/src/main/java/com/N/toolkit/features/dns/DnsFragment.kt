package com.N.toolkit.features.dns

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.PrivilegeMode
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentDnsBinding
import com.N.toolkit.features.global.ToolboxMonitorService
import com.N.toolkit.ui.SpringMotion
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class DnsFragment : Fragment() {
    private var _binding: FragmentDnsBinding? = null
    private val binding get() = _binding!!
    private var suppressListener = false

    private val dnsPresets = listOf(
        "Cloudflare" to "1dot1dot1dot1.cloudflare-dns.com",
        "Quad9" to "dns.quad9.net",
        "AdGuard" to "dns.adguard-dns.com",
        "AdGuard 无过滤" to "unfiltered.adguard-dns.com",
        "Mullvad" to "dns.mullvad.net",
        "NextDNS" to "dns.nextdns.io",
        "Google" to "dns.google"
    )

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentDnsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        suppressListener = true
        binding.swVpnDns.isChecked = ToolboxMonitorService.vpnDnsEnabled.value
        suppressListener = false

        val labels = dnsPresets.map { "${it.first} (${it.second})" }
        val presetAdapter = ArrayAdapter(ctx, android.R.layout.simple_dropdown_item_1line, labels)
        binding.actDnsPreset.setAdapter(presetAdapter)
        binding.actDnsPreset.setOnItemClickListener { _, _, position, _ ->
            binding.etDnsHost.setText(dnsPresets[position].second)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val host = ToolboxKit.readGlobalSetting(ctx, "private_dns_specifier")
            if (_binding != null && host.isNotBlank()) {
                binding.etDnsHost.setText(host)
                val idx = dnsPresets.indexOfFirst { it.second.equals(host, ignoreCase = true) }
                if (idx >= 0) binding.actDnsPreset.setText(labels[idx], false)
            }
        }

        binding.swVpnDns.setOnCheckedChangeListener { v, isChecked ->
            if (suppressListener) return@setOnCheckedChangeListener
            SpringMotion.haptic(v)
            if (isChecked && PrivilegeManager.state.value.mode.level < PrivilegeMode.ADB.level) {
                suppressListener = true
                binding.swVpnDns.isChecked = false
                suppressListener = false
                toast("需要 ADB 或更高权限")
                return@setOnCheckedChangeListener
            }
            if (isChecked) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val (mode, host) = ToolboxMonitorService.captureCurrentPrivateDns(ctx)
                    ToolboxMonitorService.setVpnDnsEnabled(ctx, true)
                    updateVpnStatusText(ToolboxMonitorService.vpnConnected.value, mode, host)
                }
            } else {
                ToolboxMonitorService.setVpnDnsEnabled(ctx, false)
            }
        }

        binding.btnApplyDns.setOnClickListener {
            val host = binding.etDnsHost.text?.toString()?.trim().orEmpty()
            if (host.isEmpty()) {
                toast("请输入 DNS 主机名")
                return@setOnClickListener
            }
            viewLifecycleOwner.lifecycleScope.launch {
                val ok1 = ToolboxKit.putGlobalSetting(ctx, "private_dns_specifier", host)
                val ok2 = ToolboxKit.putGlobalSetting(ctx, "private_dns_mode", "hostname")
                if (ok1 && ok2) {
                    ToolboxMonitorService.captureCurrentPrivateDns(ctx)
                    toast("已设置 DNS：$host")
                } else {
                    toast("设置失败，详情见日志")
                }
            }
        }

        binding.btnResetDns.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val ok = ToolboxKit.putGlobalSetting(ctx, "private_dns_mode", "opportunistic")
                if (ok) {
                    ToolboxMonitorService.captureCurrentPrivateDns(ctx)
                    toast("已设为自动")
                } else {
                    toast("设置失败，详情见日志")
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            combine(ToolboxMonitorService.vpnConnected, ToolboxMonitorService.vpnDnsEnabled) { c, e -> c to e }
                .collect { (connected, _) ->
                    val prefs = ctx.getSharedPreferences(ToolboxMonitorService.PREFS_NAME, Context.MODE_PRIVATE)
                    val savedMode = prefs.getString(ToolboxMonitorService.KEY_SAVED_DNS_MODE, "未记录") ?: "未记录"
                    val savedHost = prefs.getString(ToolboxMonitorService.KEY_SAVED_DNS_HOST, "") ?: ""
                    updateVpnStatusText(connected, savedMode, savedHost)
                }
        }
    }

    private fun updateVpnStatusText(connected: Boolean, savedMode: String, savedHost: String) {
        if (_binding == null) return
        val savedText = if (savedMode == "hostname" && savedHost.isNotBlank()) "$savedMode ($savedHost)" else savedMode
        binding.tvVpnDnsStatus.text = "VPN：${if (connected) "已连接" else "未连接"} · 当前：$savedText"
    }

    private fun toast(msg: String) = Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
