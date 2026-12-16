package com.N.toolbox.core

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

/**
 * 全局可复用特权与系统工具函数库
 */
object ToolboxKit {

    /** 统一特权 Shell 执行入口 */
    suspend fun execShell(cmd: String, log: Boolean = true): ShellResult =
        PrivilegeManager.exec(cmd, log)

    /** 自我授予运行时/受保护权限（需 Shizuku 或 Root） */
    suspend fun grantSelfPermission(context: Context, permission: String): Boolean {
        if (PrivilegeManager.state.value.mode.level < PrivilegeMode.SHIZUKU.level) return false
        return execShell("pm grant ${context.packageName} $permission").success
    }

    /** 检查并自动授予 WRITE_SECURE_SETTINGS */
    suspend fun ensureWriteSecureSettings(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        if (PrivilegeManager.state.value.mode.level >= PrivilegeMode.SHIZUKU.level) {
            grantSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS)
            PrivilegeManager.refreshPrivilege()
            return ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED
        }
        return false
    }

    /** 检查并自动授予悬浮窗权限；失败时跳转系统设置 */
    suspend fun ensureOverlayPermission(context: Context): Boolean {
        if (Settings.canDrawOverlays(context)) return true
        if (PrivilegeManager.state.value.mode.level >= PrivilegeMode.SHIZUKU.level) {
            execShell("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
            if (Settings.canDrawOverlays(context)) return true
        }
        withContext(Dispatchers.Main) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
        return false
    }

    /** 检查并自动授予 UsageStats 权限 */
    suspend fun ensureUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName
        )
        if (mode == AppOpsManager.MODE_ALLOWED) return true
        if (PrivilegeManager.state.value.mode.level >= PrivilegeMode.SHIZUKU.level) {
            execShell("appops set ${context.packageName} GET_USAGE_STATS allow")
            val recheck = appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
            if (recheck == AppOpsManager.MODE_ALLOWED) return true
        }
        return false
    }

    /** 读取 Settings.Global */
    suspend fun readGlobalSetting(context: Context, key: String): String {
        val direct = try {
            Settings.Global.getString(context.contentResolver, key)
        } catch (_: Exception) {
            null
        }
        if (!direct.isNullOrBlank() && direct != "null") return direct.trim()
        val res = execShell("settings get global $key", log = false)
        val out = res.output.trim()
        return if (res.success && out.isNotBlank() && out != "null") out else ""
    }

    /** 读取 Settings.System */
    suspend fun readSystemSetting(context: Context, key: String): String {
        val direct = try {
            Settings.System.getString(context.contentResolver, key)
        } catch (_: Exception) {
            null
        }
        if (!direct.isNullOrBlank() && direct != "null") return direct.trim()
        val res = execShell("settings get system $key", log = false)
        val out = res.output.trim()
        return if (res.success && out.isNotBlank() && out != "null") out else ""
    }

    /** 读取 Settings.Secure */
    suspend fun readSecureSetting(context: Context, key: String): String {
        val direct = try {
            Settings.Secure.getString(context.contentResolver, key)
        } catch (_: Exception) {
            null
        }
        if (!direct.isNullOrBlank() && direct != "null") return direct.trim()
        val res = execShell("settings get secure $key", log = false)
        val out = res.output.trim()
        return if (res.success && out.isNotBlank() && out != "null") out else ""
    }

    /** 写入 Settings.Global（失败时自动自我授予 WRITE_SECURE_SETTINGS 后重试） */
    suspend fun putGlobalSetting(context: Context, key: String, value: String): Boolean {
        val directOk = try {
            Settings.Global.putString(context.contentResolver, key, value)
        } catch (_: SecurityException) {
            false
        }
        if (directOk) return true

        if (ensureWriteSecureSettings(context)) {
            val retryOk = try {
                Settings.Global.putString(context.contentResolver, key, value)
            } catch (_: SecurityException) {
                false
            }
            if (retryOk) return true
        }
        return execShell("settings put global $key $value").success
    }

    /** 写入 Settings.System */
    suspend fun putSystemSetting(context: Context, key: String, value: String): Boolean {
        val directOk = try {
            Settings.System.putString(context.contentResolver, key, value)
        } catch (_: SecurityException) {
            false
        }
        if (directOk) return true

        if (ensureWriteSecureSettings(context)) {
            val retryOk = try {
                Settings.System.putString(context.contentResolver, key, value)
            } catch (_: SecurityException) {
                false
            }
            if (retryOk) return true
        }
        return execShell("settings put system $key $value").success
    }

    /** 写入 Settings.Secure（失败时自动自我授予 WRITE_SECURE_SETTINGS 后重试） */
    suspend fun putSecureSetting(context: Context, key: String, value: String): Boolean {
        val directOk = try {
            Settings.Secure.putString(context.contentResolver, key, value)
        } catch (_: SecurityException) {
            false
        }
        if (directOk) return true

        if (ensureWriteSecureSettings(context)) {
            val retryOk = try {
                Settings.Secure.putString(context.contentResolver, key, value)
            } catch (_: SecurityException) {
                false
            }
            if (retryOk) return true
        }
        return execShell("settings put secure $key $value").success
    }

    /** 获取当前前台应用包名 */
    suspend fun getForegroundApp(): String? = withContext(Dispatchers.IO) {
        if (PrivilegeManager.state.value.mode.level < PrivilegeMode.SHIZUKU.level) return@withContext null
        val cmd = "dumpsys activity activities | grep -E 'topResumedActivity=|mResumedActivity:' | head -n 1"
        val res = execShell(cmd, log = false)
        if (!res.success) return@withContext null
        val match = Regex("([a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+)/").find(res.output)
        match?.groupValues?.get(1)
    }

    /** 持续监听前台应用变化流 */
    fun observeForegroundApp(intervalMs: Long = 1500L): Flow<String?> = flow {
        while (currentCoroutineContext().isActive) {
            emit(getForegroundApp())
            delay(intervalMs)
        }
    }.distinctUntilChanged()

    /** 读取 sysfs 节点 */
    suspend fun readSysfs(path: String): String? = withContext(Dispatchers.IO) {
        try {
            val f = File(path)
            if (f.canRead()) return@withContext f.readText().trim()
        } catch (_: Exception) {
        }
        if (PrivilegeManager.state.value.mode.level >= PrivilegeMode.SHIZUKU.level) {
            val res = execShell("cat $path 2>/dev/null", log = false)
            if (res.success && res.output.isNotBlank()) return@withContext res.output.trim()
        }
        null
    }

    /** 写入 sysfs 节点（需 Root） */
    suspend fun writeSysfs(path: String, value: String): Boolean =
        execShell("echo '$value' > $path").success

    /** 读取电池温度(℃)与充放电功率(W)，支持插电瞬时状态与 sysfs 回退 */
    fun readBatteryTempAndPower(context: Context): Pair<Float, Float> {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tempC = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isCharging = plugged != 0 ||
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val bm = context.getSystemService(BatteryManager::class.java)
        var rawUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (rawUa == 0 || rawUa == Int.MIN_VALUE) {
            rawUa = try {
                File("/sys/class/power_supply/battery/current_now").readText().trim().toInt()
            } catch (_: Exception) {
                0
            }
        }
        val mv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3800) ?: 3800

        val amps = if (abs(rawUa) > 10_000) abs(rawUa) / 1_000_000f else abs(rawUa) / 1_000f
        val wattsAbs = amps * (mv / 1000f)
        val signedWatts = if (isCharging) wattsAbs else -wattsAbs
        return tempC to signedWatts
    }

    /** 读取 GPU 当前频率 (MHz) */
    suspend fun readGpuFreqMhz(): Int {
        val paths = listOf(
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/kernel/gpu/gpu_clock"
        )
        for (p in paths) {
            val raw = readSysfs(p)?.toLongOrNull() ?: continue
            return when {
                raw > 1_000_000L -> (raw / 1_000_000L).toInt()
                raw > 1_000L -> (raw / 1_000L).toInt()
                else -> raw.toInt()
            }
        }
        return 0
    }
}
