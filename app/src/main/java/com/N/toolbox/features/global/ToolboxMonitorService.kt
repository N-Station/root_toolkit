package com.N.toolbox.features.global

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
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.features.perf.PerfStatsHolder
import com.N.toolbox.features.scheduler.SchedulerEngine
import com.N.toolbox.features.scheduler.SchedulerMode
import com.N.toolbox.ui.MainActivity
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
    private var batteryLoopJob: Job? = null
    private var appMonitorJob: Job? = null
    private var lastVpnActive: Boolean? = null

    private var activeRulePkg: String? = null
    private var savedBrightnessMode: String? = null
    private var savedLocationMode: String? = null
    private var modifiedSchedulerForApp = false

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

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _vpnDnsEnabled.value = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)
        _silentNotifyEnabled.value = prefs.getBoolean(KEY_SILENT_NOTIFY_ENABLED, true)

        startForeground(NOTIFY_ID, buildNotification(0f, 0f))
        _running.value = true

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
        startForegroundAppLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _vpnDnsEnabled.value = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)
        _silentNotifyEnabled.value = prefs.getBoolean(KEY_SILENT_NOTIFY_ENABLED, true)

        when (intent?.action) {
            ACTION_ENABLE_VPN_DNS -> {
                scope.launch {
                    captureCurrentPrivateDns(this@ToolboxMonitorService)
                    lastVpnActive = null
                    syncVpnDnsIfEnabled()
                }
            }
            ACTION_SYNC_VPN_DNS -> {
                lastVpnActive = null
                syncVpnDnsIfEnabled()
            }
            ACTION_SYNC_SILENT_NOTIFY -> {
                if (!_silentNotifyEnabled.value && !_vpnDnsEnabled.value && SchedulerEngine.getAppRules(this).isEmpty()) {
                    stopSelf()
                } else {
                    nm.notify(NOTIFY_ID, buildNotification(_latestTempC.value, _latestPowerW.value))
                }
            }
            ACTION_SYNC_APP_RULES -> {
                startForegroundAppLoop()
            }
        }
        return START_STICKY
    }

    private fun startBatteryLoop() {
        batteryLoopJob?.cancel()
        batteryLoopJob = scope.launch {
            while (isActive) {
                val (tempC, watts) = ToolboxKit.readBatteryTempAndPower(this@ToolboxMonitorService)
                _latestTempC.value = tempC
                _latestPowerW.value = watts
                PerfStatsHolder.appendBatterySample(tempC, watts)
                if (_silentNotifyEnabled.value) {
                    nm.notify(NOTIFY_ID, buildNotification(tempC, watts))
                }
                delay(1000L)
            }
        }
    }

    private fun startForegroundAppLoop() {
        appMonitorJob?.cancel()
        appMonitorJob = scope.launch {
            ToolboxKit.observeForegroundApp(1500L).collect { pkg ->
                val rules = SchedulerEngine.getAppRules(this@ToolboxMonitorService)
                if (rules.isEmpty()) return@collect
                if (pkg == null || pkg == packageName) return@collect

                val matched = rules.firstOrNull { it.packageName == pkg }
                if (activeRulePkg != null && activeRulePkg != pkg) {
                    restoreAfterAppLeave()
                }
                if (matched != null && activeRulePkg != pkg) {
                    activeRulePkg = pkg
                    if (matched.mode != SchedulerMode.DEFAULT) {
                        SchedulerEngine.applyMode(this@ToolboxMonitorService, matched.mode)
                        modifiedSchedulerForApp = true
                    }
                    if (matched.disableAutoBrightness) {
                        savedBrightnessMode = ToolboxKit.readSystemSetting(this@ToolboxMonitorService, "screen_brightness_mode")
                        ToolboxKit.putSystemSetting(this@ToolboxMonitorService, "screen_brightness_mode", "0")
                    }
                    if (matched.autoEnableGps) {
                        savedLocationMode = ToolboxKit.readSecureSetting(this@ToolboxMonitorService, "location_mode")
                        ToolboxKit.putSecureSetting(this@ToolboxMonitorService, "location_mode", "3")
                    }
                }
            }
        }
    }

    private suspend fun restoreAfterAppLeave() {
        savedBrightnessMode?.let { prev ->
            if (prev.isNotBlank()) ToolboxKit.putSystemSetting(this, "screen_brightness_mode", prev)
        }
        savedLocationMode?.let { prev ->
            if (prev.isNotBlank()) ToolboxKit.putSecureSetting(this, "location_mode", prev)
        }
        if (modifiedSchedulerForApp) {
            SchedulerEngine.applyMode(this, SchedulerMode.BALANCE)
        }
        activeRulePkg = null
        savedBrightnessMode = null
        savedLocationMode = null
        modifiedSchedulerForApp = false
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
                ToolboxKit.putGlobalSetting(this@ToolboxMonitorService, "private_dns_mode", "off")
                PrivilegeManager.appendLog("VPN 连接：已关闭私人 DNS")
            } else {
                val savedMode = prefs.getString(KEY_SAVED_DNS_MODE, "opportunistic") ?: "opportunistic"
                val savedHost = prefs.getString(KEY_SAVED_DNS_HOST, "") ?: ""
                if (savedMode == "hostname" && savedHost.isNotBlank()) {
                    ToolboxKit.putGlobalSetting(this@ToolboxMonitorService, "private_dns_specifier", savedHost)
                    ToolboxKit.putGlobalSetting(this@ToolboxMonitorService, "private_dns_mode", "hostname")
                } else {
                    ToolboxKit.putGlobalSetting(this@ToolboxMonitorService, "private_dns_mode", savedMode)
                }
                PrivilegeManager.appendLog("VPN 断开：已写回私人 DNS ($savedMode)")
            }
        }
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
                "电池与全局服务监控",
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
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (_silentNotifyEnabled.value) {
            val powerText = String.format(Locale.US, "%.2f W", watts)
            val tempText = String.format(Locale.US, "%.1f ℃", tempC)
            "$tempText · $powerText"
        } else {
            "RootToolbox 后台服务"
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
    }

    override fun onDestroy() {
        batteryLoopJob?.cancel()
        appMonitorJob?.cancel()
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
        const val KEY_SILENT_NOTIFY_ENABLED = "silent_notify_enabled"
        const val ACTION_ENABLE_VPN_DNS = "com.N.toolbox.ACTION_ENABLE_VPN_DNS"
        const val ACTION_SYNC_VPN_DNS = "com.N.toolbox.ACTION_SYNC_VPN_DNS"
        const val ACTION_SYNC_SILENT_NOTIFY = "com.N.toolbox.ACTION_SYNC_SILENT_NOTIFY"
        const val ACTION_SYNC_APP_RULES = "com.N.toolbox.ACTION_SYNC_APP_RULES"
        private const val CHANNEL_ID = "toolbox_silent_monitor_ch"
        private const val NOTIFY_ID = 2003

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _vpnConnected = MutableStateFlow(false)
        val vpnConnected: StateFlow<Boolean> = _vpnConnected.asStateFlow()

        private val _vpnDnsEnabled = MutableStateFlow(false)
        val vpnDnsEnabled: StateFlow<Boolean> = _vpnDnsEnabled.asStateFlow()

        private val _silentNotifyEnabled = MutableStateFlow(true)
        val silentNotifyEnabled: StateFlow<Boolean> = _silentNotifyEnabled.asStateFlow()

        private val _latestTempC = MutableStateFlow(0f)
        val latestTempC: StateFlow<Float> = _latestTempC.asStateFlow()

        private val _latestPowerW = MutableStateFlow(0f)
        val latestPowerW: StateFlow<Float> = _latestPowerW.asStateFlow()

        suspend fun captureCurrentPrivateDns(context: Context): Pair<String, String> {
            val mode = ToolboxKit.readGlobalSetting(context, "private_dns_mode").ifBlank { "opportunistic" }
            val host = ToolboxKit.readGlobalSetting(context, "private_dns_specifier")
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SAVED_DNS_MODE, mode)
                .putString(KEY_SAVED_DNS_HOST, host)
                .apply()
            return mode to host
        }

        fun setVpnDnsEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_VPN_DNS_ENABLED, enabled)
                .apply()
            _vpnDnsEnabled.value = enabled
            val intent = Intent(context, ToolboxMonitorService::class.java).apply {
                action = if (enabled) ACTION_ENABLE_VPN_DNS else ACTION_SYNC_VPN_DNS
            }
            context.startService(intent)
        }

        fun setSilentNotifyEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SILENT_NOTIFY_ENABLED, enabled)
                .apply()
            _silentNotifyEnabled.value = enabled
            val intent = Intent(context, ToolboxMonitorService::class.java).apply {
                action = ACTION_SYNC_SILENT_NOTIFY
            }
            if (enabled) {
                context.startForegroundService(intent)
            } else if (_running.value) {
                context.startService(intent)
            }
        }

        fun notifyAppRulesChanged(context: Context) {
            val intent = Intent(context, ToolboxMonitorService::class.java).apply {
                action = ACTION_SYNC_APP_RULES
            }
            context.startForegroundService(intent)
        }
    }
}
