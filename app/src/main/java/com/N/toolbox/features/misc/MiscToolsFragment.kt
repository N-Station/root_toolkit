package com.N.toolbox.features.misc

import android.content.ClipData
import android.content.ClipboardManager
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.N.toolbox.R
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.ui.SpringMotion
import com.N.toolbox.databinding.FragmentMiscToolsBinding
import kotlinx.coroutines.launch

class MiscToolsFragment : Fragment() {
    private var _binding: FragmentMiscToolsBinding? = null
    private val binding get() = _binding!!

    private var selectedSimSlot = 0 // 0=SIM1, 1=SIM2
    private var sim1Active = true
    private var sim2Active = false
    private var simSlotCount = 2
    private var activeSimSlots: Set<Int> = setOf(0)
    private var rawSimIso = ""
    private var rawNetIso = ""
    private var rawOpName = ""
    private var suppressKeepScreenOnListener = false
    private var suppressWirelessAdbListener = false

    private val countryPresets = listOf(
        "🇨🇳 CN",
        "🇭🇰 HK",
        "🇹🇼 TW",
        "🇺🇸 US",
        "🇯🇵 JP",
        "🇰🇷 KR",
        "🇸🇬 SG",
        "🇬🇧 GB",
        "🇩🇪 DE",
        "🇫🇷 FR",
        "🇦🇺 AU",
        "🇨🇦 CA",
        "🇷🇺 RU"
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMiscToolsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        com.N.toolbox.core.ThemeManager.applyExpressiveTypography(binding.root)
        binding.segSimSlot.setTabs(listOf("SIM 1", "SIM 2"), 0) { idx ->
            if (idx == 1 && !sim2Active && sim1Active) {
                toast("SIM 2 未激活")
                binding.segSimSlot.selectIndex(0, animate = true, notify = false)
                return@setTabs
            }
            if (idx == 0 && !sim1Active && sim2Active) {
                toast("SIM 1 未激活")
                binding.segSimSlot.selectIndex(1, animate = true, notify = false)
                return@setTabs
            }
            selectedSimSlot = idx
            refreshTelephonyInputsForSlot()
        }

        val openSimCountryPicker = View.OnClickListener { v ->
            SpringMotion.haptic(v)
            val cur = binding.etSimCountry.text?.toString()?.trim()
            com.N.toolbox.ui.Md3BottomSheet.showOptionPicker(
                context = requireContext(),
                title = "选择 SIM 国家代码",
                options = countryPresets,
                selectedValue = cur
            ) { _, chosen ->
                binding.etSimCountry.setText(chosen)
            }
        }
        binding.etSimCountry.setOnClickListener(openSimCountryPicker)
        binding.tilSimCountry.setEndIconOnClickListener(openSimCountryPicker)

        val openNetCountryPicker = View.OnClickListener { v ->
            SpringMotion.haptic(v)
            val cur = binding.etNetCountry.text?.toString()?.trim()
            com.N.toolbox.ui.Md3BottomSheet.showOptionPicker(
                context = requireContext(),
                title = "选择网络地区代码",
                options = countryPresets,
                selectedValue = cur
            ) { _, chosen ->
                binding.etNetCountry.setText(chosen)
            }
        }
        binding.etNetCountry.setOnClickListener(openNetCountryPicker)
        binding.tilNetCountry.setEndIconOnClickListener(openNetCountryPicker)

        loadInitialValues()

        SpringMotion.attachPressSquish(binding.rowReadUfs, 0.98f, 0.96f)
        binding.rowReadUfs.setOnClickListener { v ->
            SpringMotion.haptic(v)
            readUfsHealth()
        }
        SpringMotion.attachPressSquish(binding.rowViewWifi, 0.98f, 0.96f)
        binding.rowViewWifi.setOnClickListener { v ->
            SpringMotion.haptic(v)
            showSavedWifiPasswords()
        }

        binding.btnApplyWifiMac.setOnClickListener { applyWifiMac() }
        binding.btnResetWifiMac.setOnClickListener { resetWifiMac() }

        binding.btnApplyBtMac.setOnClickListener { applyBtMac() }
        binding.btnResetBtMac.setOnClickListener { resetBtMac() }

        binding.btnApplyTelephony.setOnClickListener { applyTelephonyProps() }
        binding.btnResetTelephony.setOnClickListener { resetTelephonyProps() }

        binding.swKeepScreenOn.setOnCheckedChangeListener { v, isChecked ->
            if (suppressKeepScreenOnListener) return@setOnCheckedChangeListener
            SpringMotion.haptic(v)
            toggleKeepScreenOn(isChecked)
        }

        binding.swWirelessAdb.setOnCheckedChangeListener { v, isChecked ->
            if (suppressWirelessAdbListener) return@setOnCheckedChangeListener
            SpringMotion.haptic(v)
            toggleWirelessAdb(isChecked)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshKeepScreenOnState()
        refreshWirelessAdbState()
    }

    private fun refreshKeepScreenOnState() {
        viewLifecycleOwner.lifecycleScope.launch {
            val timeoutMs = KeepScreenOnHelper.readCurrentTimeoutMs(requireContext())
            val enabled = timeoutMs >= 1_000_000_000L
            suppressKeepScreenOnListener = true
            binding.swKeepScreenOn.isChecked = enabled
            suppressKeepScreenOnListener = false
            binding.tvKeepScreenOnStatus.text = KeepScreenOnHelper.formatTimeoutLabel(timeoutMs)
        }
    }

    private fun toggleKeepScreenOn(enable: Boolean) {
        binding.swKeepScreenOn.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = KeepScreenOnHelper.setEnabled(requireContext(), enable)
            val timeoutMs = KeepScreenOnHelper.readCurrentTimeoutMs(requireContext())
            val actualEnabled = timeoutMs >= 1_000_000_000L
            suppressKeepScreenOnListener = true
            binding.swKeepScreenOn.isChecked = actualEnabled
            suppressKeepScreenOnListener = false
            binding.tvKeepScreenOnStatus.text = KeepScreenOnHelper.formatTimeoutLabel(timeoutMs)
            binding.swKeepScreenOn.isEnabled = true
            if (!ok) {
                toast("设置失败，详情见日志")
            }
        }
    }

    private fun refreshWirelessAdbState() {
        viewLifecycleOwner.lifecycleScope.launch {
            val port = ToolboxKit.execShell("getprop service.adb.tcp.port", log = false).output.trim()
            val enabled = port == "5555"
            val ip = if (enabled) {
                val routeOut = ToolboxKit.execShell("ip -4 route get 1.1.1.1 2>/dev/null", log = false).output
                Regex("src\\s+([0-9.]+)").find(routeOut)?.groupValues?.getOrNull(1).orEmpty()
            } else {
                ""
            }
            suppressWirelessAdbListener = true
            binding.swWirelessAdb.isChecked = enabled
            suppressWirelessAdbListener = false
            binding.tvWirelessAdbStatus.text = when {
                enabled && ip.isNotBlank() -> "已开启 · $ip:5555"
                enabled -> "已开启 · 端口 5555"
                else -> "已关闭"
            }
        }
    }

    private fun toggleWirelessAdb(enable: Boolean) {
        binding.swWirelessAdb.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            val cmd = if (enable) {
                "settings put global adb_enabled 1 && setprop service.adb.tcp.port 5555 && stop adbd && start adbd"
            } else {
                "setprop service.adb.tcp.port -1 && stop adbd && start adbd"
            }
            val res = ToolboxKit.execShell(cmd)
            if (!res.success) {
                ToolboxKit.logFeatureError("无线ADB调试", res.output)
                toast("操作失败，详情见日志")
            }
            refreshWirelessAdbState()
            binding.swWirelessAdb.isEnabled = true
        }
    }

    private fun cleanProp(raw: String): String =
        raw.split(",").firstOrNull { it.isNotBlank() }?.trim() ?: ""

    private fun isSimStateActive(state: String?): Boolean {
        val s = state?.trim()?.uppercase() ?: return false
        return s.isNotEmpty() &&
            s != "ABSENT" &&
            s != "UNKNOWN" &&
            s != "NOT_READY" &&
            s != "CARD_IO_ERROR"
    }

    private fun readSlotValue(raw: String, slot: Int): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val parts = trimmed.split(",").map { it.trim() }
        if (parts.size == 1) {
            return if (slot == 0) parts[0] else ""
        }
        return parts.getOrElse(slot) { "" }
    }

    /**
     * 将单值属性对齐到真实卡槽：例如 gsm.sim.state=NOT_READY,LOADED 且
     * gsm.operator.alpha=Rakuten 时，Rakuten 属于卡槽 2，而不是卡槽 1。
     */
    private fun normalizeSlotValue(raw: String, slotCount: Int, activeSlots: Set<Int>): String {
        val parts = raw.trim().split(",").map { it.trim() }
        val size = maxOf(2, slotCount, parts.size)
        val slots = MutableList(size) { "" }
        if (parts.size == 1) {
            val value = parts[0]
            if (value.isNotEmpty()) {
                val target = activeSlots.singleOrNull()?.takeIf { it in 0 until size } ?: 0
                slots[target] = value
            }
        } else {
            parts.forEachIndexed { index, value ->
                if (index < size) slots[index] = value
            }
        }
        return slots.joinToString(",")
    }

    private fun mergeSlotValue(raw: String, slot: Int, newVal: String): String {
        val parts = raw.trim().split(",").map { it.trim() }.toMutableList()
        while (parts.size <= slot) parts.add("")
        parts[slot] = newVal
        return parts.joinToString(",")
    }

    private fun refreshTelephonyInputsForSlot() {
        val simVal = readSlotValue(rawSimIso, selectedSimSlot)
        val netVal = readSlotValue(rawNetIso, selectedSimSlot)
        val opVal = readSlotValue(rawOpName, selectedSimSlot)
        binding.etSimCountry.setText(matchCountryDisplay(simVal))
        binding.etNetCountry.setText(matchCountryDisplay(netVal))
        binding.etOperatorName.setText(opVal)
    }

    private fun matchCountryDisplay(code: String): String {
        val c = code.trim().uppercase()
        if (c.isEmpty()) return ""
        return countryPresets.firstOrNull { it.endsWith(" $c") } ?: code
    }

    private fun extractCountryCode(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed.substringAfterLast(" ").trim().lowercase()
    }

    private data class SimSlotSnapshot(
        val slotIndex: Int,
        val simCountryIso: String,
        val networkCountryIso: String,
        val operatorName: String,
        val isActive: Boolean
    )

    /**
     * 双卡槽状态解析：优先通过 SubscriptionManager + TelephonyManager.createForSubscriptionId
     * 读取（参考 JHR-deve/Nrfr-Android17 的公开 Telephony API 读取方式，Apache-2.0），
     * 不包含任何内置运营商识别；失败或无权限时回退 getprop 属性解析。
     */
    private suspend fun readSimSlotsViaSystem(context: Context): List<SimSlotSnapshot> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ToolboxKit.grantSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
        }
        val subMgr = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        val telMgr = context.getSystemService(TelephonyManager::class.java) ?: return emptyList()
        val activeList = runCatching {
            @Suppress("MissingPermission")
            subMgr.activeSubscriptionInfoList.orEmpty()
        }.getOrDefault(emptyList())
        return activeList.mapNotNull { info ->
            runCatching {
                val subId = info.subscriptionId
                val slotIdx = info.simSlotIndex
                if (!SubscriptionManager.isValidSubscriptionId(subId) || slotIdx < 0) {
                    return@runCatching null
                }
                val phone = telMgr.createForSubscriptionId(subId)
                val carrier = info.carrierName?.toString()?.trim().takeUnless { it.isNullOrEmpty() }
                    ?: phone.networkOperatorName?.trim().orEmpty()
                val active = phone.simState != TelephonyManager.SIM_STATE_ABSENT &&
                    phone.simState != TelephonyManager.SIM_STATE_UNKNOWN &&
                    phone.simState != TelephonyManager.SIM_STATE_CARD_IO_ERROR
                SimSlotSnapshot(
                    slotIndex = slotIdx,
                    simCountryIso = phone.simCountryIso.orEmpty().trim().lowercase(),
                    networkCountryIso = phone.networkCountryIso.orEmpty().trim().lowercase(),
                    operatorName = carrier,
                    isActive = active
                )
            }.getOrNull()
        }.sortedBy { it.slotIndex }
    }

    private fun loadInitialValues() {
        viewLifecycleOwner.lifecycleScope.launch {
            val ctx = requireContext()
            val wifiMac = cleanProp(ToolboxKit.readSysfs("/sys/class/net/wlan0/address") ?: "")
            binding.etWifiMac.setText(wifiMac)

            val btMac = readCurrentBtMac(ctx)
            binding.etBtMac.setText(btMac)

            val sysSlots = readSimSlotsViaSystem(ctx)

            val simStateRaw = ToolboxKit.execShell("getprop gsm.sim.state", log = false).output.trim()
            val isoRaw = ToolboxKit.execShell("getprop gsm.sim.operator.iso-country", log = false).output.trim()
            val netIsoRaw = ToolboxKit.execShell("getprop gsm.operator.iso-country", log = false).output.trim()
            val opNameRaw = ToolboxKit.execShell("getprop gsm.operator.alpha", log = false).output.trim()

            // 保留空占位，避免 NOT_READY,LOADED 被错误压缩后错位到卡槽 1/2
            val states = if (simStateRaw.isEmpty()) emptyList() else simStateRaw.split(",").map { it.trim() }
            val maxSysSlot = (sysSlots.maxOfOrNull { it.slotIndex } ?: -1) + 1
            simSlotCount = maxOf(
                2,
                maxSysSlot,
                states.size,
                isoRaw.split(",").size,
                netIsoRaw.split(",").size,
                opNameRaw.split(",").size
            )

            val sysActiveSlots = sysSlots.filter { it.isActive }.map { it.slotIndex }.toSet()
            activeSimSlots = sysActiveSlots.ifEmpty {
                states.indices
                    .filter { isSimStateActive(states[it]) }
                    .toSet()
                    .ifEmpty {
                        buildSet {
                            if (readSlotValue(isoRaw, 0).isNotEmpty() || readSlotValue(opNameRaw, 0).isNotEmpty()) add(0)
                            if (readSlotValue(isoRaw, 1).isNotEmpty() || readSlotValue(opNameRaw, 1).isNotEmpty()) add(1)
                        }.ifEmpty { setOf(0) }
                    }
            }

            rawSimIso = normalizeSlotValue(isoRaw, simSlotCount, activeSimSlots)
            rawNetIso = normalizeSlotValue(netIsoRaw, simSlotCount, activeSimSlots)
            rawOpName = normalizeSlotValue(opNameRaw, simSlotCount, activeSimSlots)

            // 用 SubscriptionManager 精确卡槽数据覆写/补齐每个已激活卡槽
            sysSlots.forEach { slot ->
                if (slot.simCountryIso.isNotEmpty()) {
                    rawSimIso = mergeSlotValue(rawSimIso, slot.slotIndex, slot.simCountryIso)
                }
                if (slot.networkCountryIso.isNotEmpty()) {
                    rawNetIso = mergeSlotValue(rawNetIso, slot.slotIndex, slot.networkCountryIso)
                }
                if (slot.operatorName.isNotEmpty()) {
                    rawOpName = mergeSlotValue(rawOpName, slot.slotIndex, slot.operatorName)
                }
            }

            sim1Active = activeSimSlots.contains(0)
            sim2Active = activeSimSlots.contains(1)

            if (!sim1Active && sim2Active) {
                selectedSimSlot = 1
                binding.segSimSlot.selectIndex(1, animate = false, notify = false)
            } else if (sim1Active && !sim2Active) {
                selectedSimSlot = 0
                binding.segSimSlot.selectIndex(0, animate = false, notify = false)
            }

            refreshTelephonyInputsForSlot()


        }
    }

    private fun readUfsHealth() {
        viewLifecycleOwner.lifecycleScope.launch {
            val findCmd = "dir=$(dirname $(find /sys/devices -name 'life_time_estimation_a' 2>/dev/null | head -n 1)); " +
                "[ -d \"\$dir\" ] && echo \"\$dir|$(cat \$dir/life_time_estimation_a 2>/dev/null)|$(cat \$dir/life_time_estimation_b 2>/dev/null)|$(cat \$dir/eol_info 2>/dev/null)\""
            val res = ToolboxKit.execShell(findCmd, log = false)
            if (!res.success || res.output.isBlank()) {
                ToolboxKit.logFeatureError("UFS寿命读取", res.output.ifBlank { "未找到 UFS health_descriptor 节点" })
                binding.tvUfsHealth.text = "读取失败，详情见日志"
                return@launch
            }
            val cols = res.output.trim().split("|")
            val codeA = cols.getOrElse(1) { "" }.trim().removePrefix("0x").toIntOrNull(16) ?: 0
            val codeB = cols.getOrElse(2) { "" }.trim().removePrefix("0x").toIntOrNull(16) ?: 0
            val maxCode = maxOf(codeA, codeB)
            val consumedText = when (maxCode) {
                in 1..10 -> "已消耗 ${(maxCode - 1) * 10}-${maxCode * 10}%"
                11 -> "已超出设计寿命"
                else -> "未知"
            }
            val eol = parseUfsEol(cols.getOrElse(3) { "" })
            binding.tvUfsHealth.text = "$consumedText · $eol"
        }
    }

    private fun parseUfsEol(hexStr: String): String {
        val code = hexStr.trim().removePrefix("0x").toIntOrNull(16) ?: return "未知"
        return when (code) {
            1 -> "正常"
            2 -> "警告"
            3 -> "紧急"
            else -> "未知"
        }
    }

    private fun showSavedWifiPasswords() {
        viewLifecycleOwner.lifecycleScope.launch {
            val cmd = "cat /data/misc/apexdata/com.android.wifi/WifiConfigStore.xml 2>/dev/null || " +
                "cat /data/misc/wifi/WifiConfigStore.xml 2>/dev/null || " +
                "cat /data/misc/wifi/wpa_supplicant.conf 2>/dev/null"
            val res = ToolboxKit.execShell(cmd, log = false)
            if (!res.success || res.output.isBlank()) {
                ToolboxKit.logFeatureError("查看已保存Wi-Fi", res.output.ifBlank { "无法读取 Wi-Fi 配置文件" })
                toast("读取失败，详情见日志")
                return@launch
            }

            val entries = mutableListOf<Pair<String, String>>()
            val blocks = Regex("<WifiConfiguration>(.*?)</WifiConfiguration>", RegexOption.DOT_MATCHES_ALL)
                .findAll(res.output)
            for (b in blocks) {
                val body = b.groupValues[1]
                val ssid = Regex("<string name=\"SSID\">&quot;(.*?)&quot;</string>").find(body)?.groupValues?.get(1)
                    ?: Regex("<string name=\"SSID\">\"?(.*?)\"?</string>").find(body)?.groupValues?.get(1)
                    ?: continue
                val psk = Regex("<string name=\"PreSharedKey\">&quot;(.*?)&quot;</string>").find(body)?.groupValues?.get(1)
                    ?: Regex("<string name=\"PreSharedKey\">\"?(.*?)\"?</string>").find(body)?.groupValues?.get(1)
                    ?: "无密码"
                entries.add(ssid to psk)
            }

            if (entries.isEmpty()) {
                val wpaBlocks = Regex("network=\\{(.*?)\\}", RegexOption.DOT_MATCHES_ALL).findAll(res.output)
                for (b in wpaBlocks) {
                    val body = b.groupValues[1]
                    val ssid = Regex("ssid=\"(.*?)\"").find(body)?.groupValues?.get(1) ?: continue
                    val psk = Regex("psk=\"(.*?)\"").find(body)?.groupValues?.get(1) ?: "无密码"
                    entries.add(ssid to psk)
                }
            }

            if (entries.isEmpty()) {
                toast("未解析到已保存 Wi-Fi")
                return@launch
            }

            val ctx = requireContext()
            val display = entries.map { "${it.first}\n密码: ${it.second}" }
            val listView = ListView(ctx).apply {
                adapter = ArrayAdapter(ctx, android.R.layout.simple_list_item_1, display)
                divider = ColorDrawable(ctx.getColor(R.color.text_secondary)).apply { alpha = 60 }
                dividerHeight = 2
                setPadding(16, 8, 16, 8)
            }
            val dialog = MaterialAlertDialogBuilder(ctx)
                .setTitle("已保存的 Wi-Fi (${entries.size})")
                .setView(listView)
                .setNegativeButton("关闭", null)
                .show()
            listView.setOnItemClickListener { _, _, idx, _ ->
                val cm = ctx.getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("wifi_psk", entries[idx].second))
                toast("已复制 ${entries[idx].first} 密码")
                dialog.dismiss()
            }
        }
    }

    private fun applyWifiMac() {
        val mac = binding.etWifiMac.text.toString().trim()
        if (!isValidMac(mac)) {
            toast("MAC 格式无效")
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val cmd = "svc wifi disable && sleep 1 && ip link set wlan0 address $mac && svc wifi enable"
            val res = ToolboxKit.execShell(cmd)
            if (res.success) {
                toast("已修改 Wi-Fi MAC")
            } else {
                ToolboxKit.logFeatureError("修改Wi-Fi MAC", res.output)
                toast("修改失败，详情见日志")
            }
        }
    }

    private fun resetWifiMac() {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = ToolboxKit.execShell("svc wifi disable && sleep 1 && svc wifi enable")
            if (res.success) {
                toast("已恢复默认 MAC")
                loadInitialValues()
            } else {
                ToolboxKit.logFeatureError("恢复Wi-Fi MAC", res.output)
                toast("恢复失败，详情见日志")
            }
        }
    }

    private fun applyBtMac() {
        val mac = binding.etBtMac.text.toString().trim()
        if (!isValidMac(mac)) {
            toast("MAC 格式无效")
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = ToolboxKit.putSecureSetting(requireContext(), "bluetooth_address", mac)
            val propRes = ToolboxKit.execShell("setprop persist.vendor.service.bdroid.bdaddr $mac")
            if (ok || propRes.success) {
                toast("已修改蓝牙 MAC")
            } else {
                ToolboxKit.logFeatureError("修改蓝牙 MAC", propRes.output)
                toast("修改失败，详情见日志")
            }
        }
    }

    private fun resetBtMac() {
        viewLifecycleOwner.lifecycleScope.launch {
            val propRes = ToolboxKit.execShell("setprop persist.vendor.service.bdroid.bdaddr \"\"")
            val delRes = ToolboxKit.execShell("settings delete secure bluetooth_address", log = false)
            if (propRes.success || delRes.success) {
                ToolboxKit.execShell("svc bluetooth disable && sleep 1 && svc bluetooth enable && sleep 1", log = false)
                toast("已恢复默认并重启蓝牙")
                loadInitialValues()
            } else {
                ToolboxKit.logFeatureError("恢复蓝牙 MAC", propRes.output)
                toast("恢复失败，详情见日志")
            }
        }
    }

    private fun applyTelephonyProps() {
        val simIso = extractCountryCode(binding.etSimCountry.text.toString())
        val netIso = extractCountryCode(binding.etNetCountry.text.toString())
        val opName = binding.etOperatorName.text.toString().trim()
        val prefs = requireContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_ORIG_SIM_ISO)) {
            prefs.edit()
                .putString(KEY_ORIG_SIM_ISO, rawSimIso)
                .putString(KEY_ORIG_NET_ISO, rawNetIso)
                .putString(KEY_ORIG_OP_NAME, rawOpName)
                .apply()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val cmds = buildList {
                if (simIso.isNotEmpty()) {
                    rawSimIso = mergeSlotValue(rawSimIso, selectedSimSlot, simIso)
                    add("setprop gsm.sim.operator.iso-country \"$rawSimIso\"")
                }
                if (netIso.isNotEmpty()) {
                    rawNetIso = mergeSlotValue(rawNetIso, selectedSimSlot, netIso)
                    add("setprop gsm.operator.iso-country \"$rawNetIso\"")
                }
                if (opName.isNotEmpty()) {
                    rawOpName = mergeSlotValue(rawOpName, selectedSimSlot, opName)
                    add("setprop gsm.operator.alpha \"$rawOpName\"")
                    add("setprop gsm.sim.operator.alpha \"$rawOpName\"")
                }
            }
            if (cmds.isEmpty()) return@launch
            val res = ToolboxKit.execShell(cmds.joinToString(" && "))
            if (res.success) {
                toast("已应用设置")
            } else {
                ToolboxKit.logFeatureError("修改运营商与地区", res.output)
                toast("修改失败，详情见日志")
            }
        }
    }

    private fun resetTelephonyProps() {
        val ctx = requireContext()
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        viewLifecycleOwner.lifecycleScope.launch {
            val sysSlots = readSimSlotsViaSystem(ctx)
            var simIso = if (prefs.contains(KEY_ORIG_SIM_ISO)) {
                normalizeSlotValue(prefs.getString(KEY_ORIG_SIM_ISO, "") ?: "", simSlotCount, activeSimSlots)
            } else {
                ""
            }
            var netIso = if (prefs.contains(KEY_ORIG_NET_ISO)) {
                normalizeSlotValue(prefs.getString(KEY_ORIG_NET_ISO, "") ?: "", simSlotCount, activeSimSlots)
            } else {
                ""
            }
            var opName = if (prefs.contains(KEY_ORIG_OP_NAME)) {
                normalizeSlotValue(prefs.getString(KEY_ORIG_OP_NAME, "") ?: "", simSlotCount, activeSimSlots)
            } else {
                ""
            }
            // 优先使用系统记录的原始卡槽数据；若备份为空则使用实时系统订阅信息
            sysSlots.forEach { slot ->
                if (readSlotValue(simIso, slot.slotIndex).isEmpty() && slot.simCountryIso.isNotEmpty()) {
                    simIso = mergeSlotValue(simIso, slot.slotIndex, slot.simCountryIso)
                }
                if (readSlotValue(netIso, slot.slotIndex).isEmpty() && slot.networkCountryIso.isNotEmpty()) {
                    netIso = mergeSlotValue(netIso, slot.slotIndex, slot.networkCountryIso)
                }
                if (readSlotValue(opName, slot.slotIndex).isEmpty() && slot.operatorName.isNotEmpty()) {
                    opName = mergeSlotValue(opName, slot.slotIndex, slot.operatorName)
                }
            }
            val cmd = "setprop gsm.sim.operator.iso-country \"$simIso\" && " +
                "setprop gsm.operator.iso-country \"$netIso\" && " +
                "setprop gsm.operator.alpha \"$opName\" && " +
                "setprop gsm.sim.operator.alpha \"$opName\""
            val res = ToolboxKit.execShell(cmd)
            if (res.success) {
                prefs.edit()
                    .remove(KEY_ORIG_SIM_ISO)
                    .remove(KEY_ORIG_NET_ISO)
                    .remove(KEY_ORIG_OP_NAME)
                    .apply()
                toast("已恢复默认")
                loadInitialValues()
            } else {
                ToolboxKit.logFeatureError("恢复运营商与地区", res.output)
                toast("恢复失败，详情见日志")
            }
        }
    }

    private suspend fun readCurrentBtMac(ctx: Context): String {
        val macRegex = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
        fun pickValid(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val match = macRegex.find(raw)?.value ?: return null
            return if (isRealMac(match)) match.uppercase() else null
        }

        pickValid(ToolboxKit.readSecureSetting(ctx, "bluetooth_address"))?.let { return it }

        val dumpRes = ToolboxKit.execShell(
            "dumpsys bluetooth_manager 2>/dev/null | grep -iE 'address:|mAddress:' | head -n 5",
            log = false
        )
        if (dumpRes.success) {
            for (line in dumpRes.output.lineSequence()) {
                pickValid(line)?.let { return it }
            }
        }

        val propCmds = listOf(
            "getprop persist.vendor.service.bdroid.bdaddr",
            "getprop ro.boot.btmacaddr",
            "settings get secure bluetooth_address"
        )
        for (cmd in propCmds) {
            val res = ToolboxKit.execShell(cmd, log = false)
            if (res.success) {
                pickValid(res.output)?.let { return it }
            }
        }

        pickValid(ToolboxKit.readSysfs("/sys/class/bluetooth/hci0/address"))?.let { return it }
        return ""
    }

    private fun isRealMac(mac: String): Boolean =
        isValidMac(mac) && mac != "02:00:00:00:00:00" && mac != "00:00:00:00:00:00"

    private fun isValidMac(mac: String): Boolean =
        Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$").matches(mac)

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val PREFS = "misc_tools_prefs"
        private const val KEY_ORIG_SIM_ISO = "orig_sim_iso"
        private const val KEY_ORIG_NET_ISO = "orig_net_iso"
        private const val KEY_ORIG_OP_NAME = "orig_op_name"
    }
}
