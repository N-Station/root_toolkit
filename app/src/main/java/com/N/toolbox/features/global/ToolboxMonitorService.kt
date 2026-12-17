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
import android.os.PowerManager
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.features.perf.PerfStatsHolder
import androidx.core.content.ContextCompat
import com.N.toolbox.features.scheduler.AppSceneRule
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
    private lateinit var pm: PowerManager
    private var batteryLoopJob: Job? = null
    private var appMonitorJob: Job? = null
    private var lastVpnActive: Boolean? = null

    private var activeRulePkg: String? = null
    private var didDisableAutoBrightness = false
    private var didEnableGps = false
    private var modifiedSchedulerForApp = false
    @Volatile
    private var cachedAppRules: List<AppSceneRule> = emptyList()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = syncVpnDnsIfEnabled()
        override fun onLost(network: Network) = syncVpnDnsIfEnabled()
        override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) = syncVpnDnsIfEnabled()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PrivilegeManager.init(this)
        nm = getSystemService(NotificationManager::class.java)
        cm = getSystemService(ConnectivityManager::class.java)
        pm = getSystemService(PowerManager::class.java)
        ensureChannel()

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _vpnDnsEnabled.value = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)
        _silentNotifyEnabled.value = prefs.getBoolean(KEY_SILENT_NOTIFY_ENABLED, true)

        startForeground(NOTIFY_ID, buildNotification(0f, 0f))
        _running.value = true
        broadcastMonitorState()

        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(req, networkCallback)
        } catch (_: Exception) {
        }

        cachedAppRules = SchedulerEngine.getAppRules(this)
        syncVpnDnsIfEnabled()
        startBatteryLoop()
        startForegroundAppLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (intent?.hasExtra(EXTRA_VPN_DNS_ENABLED) == true) {
            val enabled = intent.getBooleanExtra(EXTRA_VPN_DNS_ENABLED, false)
            prefs.edit().putBoolean(KEY_VPN_DNS_ENABLED, enabled).apply()
            _vpnDnsEnabled.value = enabled
        } else {
            _vpnDnsEnabled.value = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)
        }

        if (intent?.hasExtra(EXTRA_SILENT_NOTIFY_ENABLED) == true) {
            val notify = intent.getBooleanExtra(EXTRA_SILENT_NOTIFY_ENABLED, true)
            prefs.edit().putBoolean(KEY_SILENT_NOTIFY_ENABLED, notify).apply()
            _silentNotifyEnabled.value = notify
        } else {
            _silentNotifyEnabled.value = prefs.getBoolean(KEY_SILENT_NOTIFY_ENABLED, true)
        }

        intent?.getStringExtra(EXTRA_SAVED_DNS_MODE)?.let { mode ->
            val host = intent.getStringExtra(EXTRA_SAVED_DNS_HOST) ?: ""
            prefs.edit().putString(KEY_SAVED_DNS_MODE, mode).putString(KEY_SAVED_DNS_HOST, host).apply()
        }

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
                if (!_silentNotifyEnabled.value && !_vpnDnsEnabled.value && cachedAppRules.isEmpty()) {
                    stopSelf()
                } else {
                    nm.notify(NOTIFY_ID, buildNotification(_latestTempC.value, _latestPowerW.value))
                }
            }
            ACTION_SYNC_APP_RULES -> {
                val json = intent.getStringExtra(EXTRA_APP_RULES_JSON)
                if (json != null) {
                    SchedulerEngine.saveAppRulesJson(this, json)
                    cachedAppRules = SchedulerEngine.parseAppRulesJson(json)
                } else {
                    cachedAppRules = SchedulerEngine.getAppRules(this)
                }
                startForegroundAppLoop()
            }
            ACTION_REQUEST_SYNC -> broadcastMonitorState()
        }
        broadcastMonitorState()
        return START_STICKY
    }

    private fun startBatteryLoop() {
        batteryLoopJob?.cancel()
        batteryLoopJob = scope.launch {
            while (isActive) {
                if (!pm.isInteractive) {
                    delay(10_000L)
                    continue
                }
                val (tempC, watts) = ToolboxKit.readBatteryTempAndPower(this@ToolboxMonitorService)
                _latestTempC.value = tempC
                _latestPowerW.value = watts
                val now = System.currentTimeMillis()
                PerfStatsHolder.appendBatterySample(tempC, watts, now)
                sendBroadcast(
                    Intent(PerfStatsHolder.ACTION_BATTERY_SAMPLE)
                        .setPackage(packageName)
                        .putExtra("tempC", tempC)
                        .putExtra("watts", watts)
                        .putExtra("ts", now)
                )
                if (_silentNotifyEnabled.value) {
                    nm.notify(NOTIFY_ID, buildNotification(tempC, watts))
                }
                delay(2000L)
            }
        }
    }

    private fun startForegroundAppLoop() {
        appMonitorJob?.cancel()
        if (cachedAppRules.isEmpty()) {
            cachedAppRules = SchedulerEngine.getAppRules(this)
        }
        if (cachedAppRules.isEmpty()) {
            scope.launch {
                if (activeRulePkg != null) restoreAfterAppLeave()
            }
            return
        }

        appMonitorJob = scope.launch {
            var lastPkg: String? = null
            while (isActive) {
                if (!pm.isInteractive) {
                    delay(5000L)
                    continue
                }
                val rules = cachedAppRules
                if (rules.isEmpty()) {
                    if (activeRulePkg != null) restoreAfterAppLeave()
                    break
                }
                val pkg = ToolboxKit.getForegroundApp()
                if (pkg != null && pkg != lastPkg) {
                    lastPkg = pkg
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
                            val curBrightness = ToolboxKit.readSystemSetting(
                                this@ToolboxMonitorService,
                                "screen_brightness_mode"
                            )
                            if (curBrightness == "1") {
                                didDisableAutoBrightness = true
                                ToolboxKit.putSystemSetting(
                                    this@ToolboxMonitorService,
                                    "screen_brightness_mode",
                                    "0"
                                )
                            }
                        }
                        if (matched.autoEnableGps) {
                            val gpsOn = ToolboxKit.isLocationEnabled(this@ToolboxMonitorService)
                            if (!gpsOn) {
                                val ok = ToolboxKit.setLocationEnabled(this@ToolboxMonitorService, true)
                                didEnableGps = ok
                                if (!ok) {
                                    ToolboxKit.logFeatureError("自动开启GPS", "cmd location / location_mode 写入失败")
                                }
                            }
                        }
                    }
                }
                delay(1500L)
            }
        }
    }

    private suspend fun restoreAfterAppLeave() {
        if (didDisableAutoBrightness) {
            ToolboxKit.putSystemSetting(this, "screen_brightness_mode", "1")
        }
        if (didEnableGps) {
            ToolboxKit.setLocationEnabled(this, false)
        }
        if (modifiedSchedulerForApp) {
            SchedulerEngine.applyMode(this, SchedulerMode.BALANCE)
        }
        activeRulePkg = null
        didDisableAutoBrightness = false
        didEnableGps = false
        modifiedSchedulerForApp = false
    }

    private fun syncVpnDnsIfEnabled() {
        val activeVpn = isVpnActiveNow()
        _vpnConnected.value = activeVpn

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)
        _vpnDnsEnabled.value = enabled
        broadcastMonitorState()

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

    private fun broadcastMonitorState() {
        sendBroadcast(
            Intent(PerfStatsHolder.ACTION_MONITOR_STATE)
                .setPackage(packageName)
                .putExtra("running", _running.value)
                .putExtra("vpnConnected", _vpnConnected.value)
                .putExtra("vpnDnsEnabled", _vpnDnsEnabled.value)
                .putExtra("silentNotifyEnabled", _silentNotifyEnabled.value)
                .putExtra("tempC", _latestTempC.value)
                .putExtra("powerW", _latestPowerW.value)
        )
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
            "RootToolkit 后台服务"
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
        broadcastMonitorState()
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
        const val ACTION_REQUEST_SYNC = "com.N.toolbox.ACTION_REQUEST_SYNC"

        private const val EXTRA_VPN_DNS_ENABLED = "extra_vpn_dns_enabled"
        private const val EXTRA_SILENT_NOTIFY_ENABLED = "extra_silent_notify_enabled"
        private const val EXTRA_SAVED_DNS_MODE = "extra_saved_dns_mode"
        private const val EXTRA_SAVED_DNS_HOST = "extra_saved_dns_host"
        private const val EXTRA_APP_RULES_JSON = "extra_app_rules_json"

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

        fun applyRemoteBattery(tempC: Float, powerW: Float) {
            _latestTempC.value = tempC
            _latestPowerW.value = powerW
        }

        fun applyRemoteState(
            running: Boolean,
            vpnConnected: Boolean,
            vpnDnsEnabled: Boolean,
            silentNotifyEnabled: Boolean,
            tempC: Float,
            powerW: Float
        ) {
            _running.value = running
            _vpnConnected.value = vpnConnected
            _vpnDnsEnabled.value = vpnDnsEnabled
            _silentNotifyEnabled.value = silentNotifyEnabled
            _latestTempC.value = tempC
            _latestPowerW.value = powerW
        }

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
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putBoolean(KEY_VPN_DNS_ENABLED, enabled).apply()
            _vpnDnsEnabled.value = enabled
            val intent = Intent(context, ToolboxMonitorService::class.java).apply {
                action = if (enabled) ACTION_ENABLE_VPN_DNS else ACTION_SYNC_VPN_DNS
                putExtra(EXTRA_VPN_DNS_ENABLED, enabled)
                putExtra(EXTRA_SAVED_DNS_MODE, prefs.getString(KEY_SAVED_DNS_MODE, "opportunistic"))
                putExtra(EXTRA_SAVED_DNS_HOST, prefs.getString(KEY_SAVED_DNS_HOST, ""))
            }
            context.startForegroundService(intent)
        }

        fun setSilentNotifyEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SILENT_NOTIFY_ENABLED, enabled)
                .apply()
            _silentNotifyEnabled.value = enabled
            val intent = Intent(context, ToolboxMonitorService::class.java).apply {
                action = ACTION_SYNC_SILENT_NOTIFY
                putExtra(EXTRA_SILENT_NOTIFY_ENABLED, enabled)
            }
            if (enabled) {
                context.startForegroundService(intent)
            } else if (_running.value) {
                context.startService(intent)
            }
        }

        fun notifyAppRulesChanged(context: Context) {
            val json = SchedulerEngine.exportAppRulesJson(context)
            val intent = Intent(context, ToolboxMonitorService::class.java).apply {
                action = ACTION_SYNC_APP_RULES
                putExtra(EXTRA_APP_RULES_JSON, json)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
