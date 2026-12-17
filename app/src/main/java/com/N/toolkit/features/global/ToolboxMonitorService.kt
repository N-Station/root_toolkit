package com.N.toolkit.features.global

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.features.perf.PerfStatsHolder
import com.N.toolkit.features.power.BatterySessionStore
import com.N.toolkit.features.scheduler.AppSceneRule
import com.N.toolkit.features.scheduler.SchedulerEngine
import com.N.toolkit.features.scheduler.SchedulerMode
import com.N.toolkit.ui.MainActivity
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
    private var lastNotifyTitle: String? = null
    private var lastHighTempAlertTs: Long = 0L
    private var lastLowTempAlertTs: Long = 0L
    private var lastNotifyUpdateTs: Long = 0L
    private var lastOffEventSampleTs: Long = 0L
    private var cachedMainPendingIntent: PendingIntent? = null

    private var activeRulePkg: String? = null
    private var didDisableAutoBrightness = false
    private var didEnableGps = false
    private var modifiedSchedulerForApp = false
    @Volatile
    private var cachedAppRules: List<AppSceneRule> = emptyList()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = syncVpnDnsIfEnabled()
        override fun onLost(network: Network) = syncVpnDnsIfEnabled()
    }

    /**
     * 事件驱动电源/亮灭屏广播：
     * - 熄屏时立即停止轮询协程，实现零后台唤醒
     * - 亮屏、插拔电源或电量变化时即时记录一次会话采样
     */
    private val powerEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                Intent.ACTION_SCREEN_OFF -> {
                    batteryLoopJob?.cancel()
                    batteryLoopJob = null
                    appMonitorJob?.cancel()
                    appMonitorJob = null
                    scope.launch {
                        BatterySessionStore.onScreenStateChanged(this@ToolboxMonitorService, false)
                        sampleBatteryOnce(screenOn = false)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    scope.launch {
                        BatterySessionStore.onScreenStateChanged(this@ToolboxMonitorService, true)
                    }
                    startBatteryLoopIfInteractive()
                    startForegroundAppLoopIfInteractive()
                }
                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED -> {
                    scope.launch {
                        sampleBatteryOnce(screenOn = pm.isInteractive)
                    }
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    if (!pm.isInteractive) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastOffEventSampleTs >= 60_000L) {
                            lastOffEventSampleTs = now
                            scope.launch { sampleBatteryOnce(screenOn = false) }
                        }
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PrivilegeManager.init(this)
        nm = getSystemService(NotificationManager::class.java)
        cm = getSystemService(ConnectivityManager::class.java)
        pm = getSystemService(PowerManager::class.java)
        ensureChannels()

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

        val powerFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        ContextCompat.registerReceiver(this, powerEventReceiver, powerFilter, ContextCompat.RECEIVER_EXPORTED)

        cachedAppRules = SchedulerEngine.getAppRules(this)
        syncVpnDnsIfEnabled()
        startBatteryLoopIfInteractive()
        startForegroundAppLoopIfInteractive()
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
                    lastNotifyTitle = null
                    updateNotificationIfChanged(_latestTempC.value, _latestPowerW.value)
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
                startForegroundAppLoopIfInteractive()
            }
            ACTION_REQUEST_SYNC -> Unit
        }
        broadcastMonitorState()
        return START_STICKY
    }

    private fun startBatteryLoopIfInteractive() {
        batteryLoopJob?.cancel()
        if (!pm.isInteractive) {
            batteryLoopJob = null
            return
        }
        batteryLoopJob = scope.launch {
            while (isActive && pm.isInteractive) {
                sampleBatteryOnce(screenOn = true)
                delay(BATTERY_SAMPLE_INTERVAL_MS)
            }
        }
    }

    private fun sampleBatteryOnce(screenOn: Boolean) {
        val snap = ToolboxKit.readBatterySnapshot(this@ToolboxMonitorService)
        val now = System.currentTimeMillis()
        _latestTempC.value = snap.tempC
        _latestPowerW.value = snap.powerW
        BatterySessionStore.recordSample(this@ToolboxMonitorService, snap, screenOn, now)
        if (screenOn) {
            sendBroadcast(
                Intent(PerfStatsHolder.ACTION_BATTERY_SAMPLE)
                    .setPackage(packageName)
                    .putExtra("tempC", snap.tempC)
                    .putExtra("watts", snap.powerW)
                    .putExtra("ts", now)
            )
            if (_silentNotifyEnabled.value) {
                updateNotificationIfChanged(snap.tempC, snap.powerW)
            }
        }
        maybeAlertHighTemp(snap.tempC, now)
    }

    private fun updateNotificationIfChanged(tempC: Float, watts: Float) {
        val title = formatNotifyTitle(tempC, watts)
        if (title == lastNotifyTitle) return
        val now = SystemClock.elapsedRealtime()
        if (lastNotifyTitle != null && now - lastNotifyUpdateTs < NOTIFY_UPDATE_INTERVAL_MS) return
        lastNotifyTitle = title
        lastNotifyUpdateTs = now
        nm.notify(NOTIFY_ID, buildNotification(tempC, watts))
    }

    private fun maybeAlertHighTemp(tempC: Float, now: Long) {
        if (!BatterySessionStore.isTempAlertEnabled(this)) return
        val lowTh = BatterySessionStore.getTempAlertLowThreshold(this)
        val highTh = BatterySessionStore.getTempAlertThreshold(this)
        val title: String
        val text: String
        when {
            tempC >= highTh && now - lastHighTempAlertTs >= 600_000L -> {
                lastHighTempAlertTs = now
                title = String.format(Locale.US, "电池高温提醒：%.1f ℃", tempC)
                text = String.format(Locale.US, "已超过设定高温阈值 %.1f ℃，建议降低负载或暂停快充", highTh)
            }
            tempC <= lowTh && now - lastLowTempAlertTs >= 600_000L -> {
                lastLowTempAlertTs = now
                title = String.format(Locale.US, "电池低温提醒：%.1f ℃", tempC)
                text = String.format(Locale.US, "已低于设定低温阈值 %.1f ℃，低温环境建议避免大功率快充", lowTh)
            }
            else -> return
        }
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = Notification.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(ALERT_NOTIFY_ID, notif)
    }

    private fun startForegroundAppLoopIfInteractive() {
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
        if (!pm.isInteractive) return

        appMonitorJob = scope.launch {
            var lastPkg: String? = null
            while (isActive && pm.isInteractive) {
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
                delay(FOREGROUND_POLL_INTERVAL_MS)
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
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_VPN_DNS_ENABLED, false)
        val changed = _vpnConnected.value != activeVpn || _vpnDnsEnabled.value != enabled
        _vpnConnected.value = activeVpn
        _vpnDnsEnabled.value = enabled
        if (changed) broadcastMonitorState()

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

    private fun ensureChannels() {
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

            val alertCh = NotificationChannel(
                ALERT_CHANNEL_ID,
                "电池高温提醒",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(alertCh)
        }
    }

    private fun formatNotifyTitle(tempC: Float, watts: Float): String {
        return if (_silentNotifyEnabled.value) {
            String.format(Locale.US, "%.1f ℃ · %.2f W", tempC, watts)
        } else {
            "RootToolkit 后台服务"
        }
    }

    private fun mainPendingIntent(): PendingIntent {
        cachedMainPendingIntent?.let { return it }
        val intent = Intent(this, MainActivity::class.java)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ).also { cachedMainPendingIntent = it }
    }

    private fun buildNotification(tempC: Float, watts: Float): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(formatNotifyTitle(tempC, watts))
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(mainPendingIntent())
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val restartIntent = Intent(applicationContext, ToolboxMonitorService::class.java)
        try {
            ContextCompat.startForegroundService(applicationContext, restartIntent)
        } catch (_: Throwable) {
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            cachedMainPendingIntent = null
            BatterySessionStore.trimMemory()
        }
    }

    override fun onDestroy() {
        batteryLoopJob?.cancel()
        appMonitorJob?.cancel()
        try {
            cm.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(powerEventReceiver)
        } catch (_: Exception) {
        }
        cachedAppRules = emptyList()
        cachedMainPendingIntent = null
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
        const val ACTION_ENABLE_VPN_DNS = "com.N.toolkit.ACTION_ENABLE_VPN_DNS"
        const val ACTION_SYNC_VPN_DNS = "com.N.toolkit.ACTION_SYNC_VPN_DNS"
        const val ACTION_SYNC_SILENT_NOTIFY = "com.N.toolkit.ACTION_SYNC_SILENT_NOTIFY"
        const val ACTION_SYNC_APP_RULES = "com.N.toolkit.ACTION_SYNC_APP_RULES"
        const val ACTION_REQUEST_SYNC = "com.N.toolkit.ACTION_REQUEST_SYNC"

        private const val EXTRA_VPN_DNS_ENABLED = "extra_vpn_dns_enabled"
        private const val EXTRA_SILENT_NOTIFY_ENABLED = "extra_silent_notify_enabled"
        private const val EXTRA_SAVED_DNS_MODE = "extra_saved_dns_mode"
        private const val EXTRA_SAVED_DNS_HOST = "extra_saved_dns_host"
        private const val EXTRA_APP_RULES_JSON = "extra_app_rules_json"

        private const val CHANNEL_ID = "toolbox_silent_monitor_ch"
        private const val ALERT_CHANNEL_ID = "toolbox_battery_temp_alert_ch"
        private const val NOTIFY_ID = 2003
        private const val ALERT_NOTIFY_ID = 2004
        private const val BATTERY_SAMPLE_INTERVAL_MS = 5_000L
        private const val FOREGROUND_POLL_INTERVAL_MS = 3_000L
        private const val NOTIFY_UPDATE_INTERVAL_MS = 10_000L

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
