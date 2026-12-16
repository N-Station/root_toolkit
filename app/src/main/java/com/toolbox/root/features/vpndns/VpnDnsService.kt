package com.toolbox.root.features.vpndns

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import com.toolbox.root.core.PrivilegeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class VpnDnsService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var cm: ConnectivityManager
    private var lastVpnActive: Boolean? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            checkAndSyncVpnState()
        }

        override fun onLost(network: Network) {
            checkAndSyncVpnState()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            checkAndSyncVpnState()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(2002, buildNotification())
        _running.value = true
        cm = getSystemService(ConnectivityManager::class.java)

        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(req, networkCallback)
        checkAndSyncVpnState()
    }

    private fun checkAndSyncVpnState() {
        val activeVpn = isVpnActiveNow()
        if (lastVpnActive == activeVpn) return
        lastVpnActive = activeVpn
        _vpnConnected.value = activeVpn

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val restoreMode = prefs.getString(KEY_RESTORE_MODE, "opportunistic") ?: "opportunistic"
        val restoreHost = prefs.getString(KEY_RESTORE_HOST, "") ?: ""

        scope.launch {
            if (activeVpn) {
                PrivilegeManager.exec("settings put global private_dns_mode off")
                PrivilegeManager.appendLog("检测到 VPN 已连接 -> 自动关闭私人 DNS")
            } else {
                val cmd = if (restoreMode == "hostname" && restoreHost.isNotBlank()) {
                    "settings put global private_dns_mode hostname && settings put global private_dns_specifier $restoreHost"
                } else {
                    "settings put global private_dns_mode $restoreMode"
                }
                PrivilegeManager.exec(cmd)
                PrivilegeManager.appendLog("检测到 VPN 已断开 -> 自动恢复私人 DNS ($restoreMode)")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun isVpnActiveNow(): Boolean {
        return cm.allNetworks.any { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    private fun buildNotification(): Notification {
        val channelId = "vpn_dns_ch"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, "VPN 私人 DNS 自动联动", NotificationManager.IMPORTANCE_LOW)
            )
        }
        return Notification.Builder(this, channelId)
            .setContentTitle("VPN 私人 DNS 联动运行中")
            .setContentText("正在监听 VPN 状态并自动切换私人 DNS")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .build()
    }

    override fun onDestroy() {
        try {
            cm.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
        scope.cancel()
        _running.value = false
        super.onDestroy()
    }

    companion object {
        const val PREFS_NAME = "vpn_dns_prefs"
        const val KEY_RESTORE_MODE = "restore_mode"
        const val KEY_RESTORE_HOST = "restore_host"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _vpnConnected = MutableStateFlow(false)
        val vpnConnected: StateFlow<Boolean> = _vpnConnected.asStateFlow()
    }
}
