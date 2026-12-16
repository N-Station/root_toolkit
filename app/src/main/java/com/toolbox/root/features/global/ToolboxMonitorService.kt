package com.toolbox.root.features.global

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.core.ToolboxKit
import com.toolbox.root.features.perf.PerfStatsHolder
import com.toolbox.root.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class ToolboxMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var nm: NotificationManager
    private lateinit var cm: ConnectivityManager
    private var loopJob: Job? = null
    private var lastVpnActive: Boolean? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = syncVpnDnsIfEnabled()
        override fun onLost(network: Network) = syncVpnDnsIfEnabled()
        override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) = syncVpnDnsIfEnabled()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        cm = getSystemService(ConnectivityManager::class.java)
        ensureChannel()
        startForeground(NOTIFY_ID, buildNotification(0f, 0f))
        _running.value = true

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _vpnDnsEnabled.value = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)

        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(req, networkCallback)
        } catch (_: Exception) {
        }
        syncVpnDnsIfEnabled()
        startBatteryLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SYNC_VPN_DNS) {
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _vpnDnsEnabled.value = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)
            lastVpnActive = null
            syncVpnDnsIfEnabled()
        }
        return START_STICKY
    }

    private fun startBatteryLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            while (isActive) {
                val (tempC, watts) = ToolboxKit.readBatteryTempAndPower(this@ToolboxMonitorService)
                _latestTempC.value = tempC
                _latestPowerW.value = watts
                PerfStatsHolder.appendPowerSample(watts)
                nm.notify(NOTIFY_ID, buildNotification(tempC, watts))
                delay(2000L)
            }
        }
    }

    private fun syncVpnDnsIfEnabled() {
        val activeVpn = isVpnActiveNow()
        _vpnConnected.value = activeVpn

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)
        _vpnDnsEnabled.value = enabled
        if (!enabled) {
            lastVpnActive = activeVpn
            return
        }

        if (lastVpnActive == activeVpn) return
        lastVpnActive = activeVpn

        scope.launch {
            if (activeVpn) {
                val curMode = readGlobalSetting("private_dns_mode").ifBlank { "opportunistic" }
                val curHost = readGlobalSetting("private_dns_specifier")
                if (curMode != "off") {
                    prefs.edit()
                        .putString(KEY_SAVED_DNS_MODE, curMode)
                        .putString(KEY_SAVED_DNS_HOST, curHost)
                        .apply()
                }
                PrivilegeManager.exec("settings put global private_dns_mode off")
                PrivilegeManager.appendLog("VPN 已连接 -> 已保存原私人 DNS ($curMode) 并自动关闭")
            } else {
                val savedMode = prefs.getString(KEY_SAVED_DNS_MODE, "opportunistic") ?: "opportunistic"
                val savedHost = prefs.getString(KEY_SAVED_DNS_HOST, "") ?: ""
                val cmd = if (savedMode == "hostname" && savedHost.isNotBlank()) {
                    "settings put global private_dns_mode hostname && settings put global private_dns_specifier $savedHost"
                } else {
                    "settings put global private_dns_mode $savedMode"
                }
                PrivilegeManager.exec(cmd)
                PrivilegeManager.appendLog("VPN 已断开 -> 已恢复原私人 DNS ($savedMode)")
            }
        }
    }

    private suspend fun readGlobalSetting(key: String): String {
        val direct = try {
            Settings.Global.getString(contentResolver, key)
        } catch (_: Exception) {
            null
        }
        if (!direct.isNullOrBlank() && direct != "null") return direct.trim()
        val res = PrivilegeManager.exec("settings get global $key", log = false)
        val out = res.output.trim()
        return if (res.success && out.isNotBlank() && out != "null") out else ""
    }

    @Suppress("DEPRECATION")
    private fun isVpnActiveNow(): Boolean {
        return try {
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "电池温度与功率静音监控",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(tempC: Float, watts: Float): Notification {
        val powerText = String.format(Locale.US, "%.2f W", watts)
        val tempText = String.format(Locale.US, "%.1f ℃", tempC)
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("电池温度 $tempText · 功率 $powerText")
            .setContentText(if (watts < 0f) "放电中 (负值表示放电)" else "充电中")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
    }

    override fun onDestroy() {
        loopJob?.cancel()
        try {
            cm.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
        scope.cancel()
        _running.value = false
        super.onDestroy()
    }

    companion object {
        const val PREFS_NAME = "global_toolbox_prefs"
        const val KEY_VPN_DNS_ENABLED = "vpn_dns_enabled"
        const val KEY_SAVED_DNS_MODE = "saved_dns_mode"
        const val KEY_SAVED_DNS_HOST = "saved_dns_host"
        const val ACTION_SYNC_VPN_DNS = "com.toolbox.root.ACTION_SYNC_VPN_DNS"
        private const val CHANNEL_ID = "toolbox_silent_monitor_ch"
        private const val NOTIFY_ID = 2003

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _vpnConnected = MutableStateFlow(false)
        val vpnConnected: StateFlow<Boolean> = _vpnConnected.asStateFlow()

        private val _vpnDnsEnabled = MutableStateFlow(false)
        val vpnDnsEnabled: StateFlow<Boolean> = _vpnDnsEnabled.asStateFlow()

        private val _latestTempC = MutableStateFlow(0f)
        val latestTempC: StateFlow<Float> = _latestTempC.asStateFlow()

        private val _latestPowerW = MutableStateFlow(0f)
        val latestPowerW: StateFlow<Float> = _latestPowerW.asStateFlow()

        fun setVpnDnsEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_VPN_DNS_ENABLED, enabled)
                .apply()
            _vpnDnsEnabled.value = enabled
            val intent = Intent(context, ToolboxMonitorService::class.java).apply {
                action = ACTION_SYNC_VPN_DNS
            }
            context.startService(intent)
        }
    }
}
