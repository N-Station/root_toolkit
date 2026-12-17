package com.N.toolkit.core

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.N.toolkit.features.appmanager.AppAdapter
import com.N.toolkit.features.appmanager.AppInfoItem
import com.N.toolkit.features.appmanager.AppManagerHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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

data class BatterySnapshot(
    val level: Int,
    val isCharging: Boolean,
    val isFull: Boolean,
    val plugged: Int,
    val tempC: Float,
    val voltageMv: Int,
    val currentMa: Float,
    val powerW: Float,
    val chargeCounterUah: Long,
    val chargeFullUah: Long,
    val designCapacityUah: Long,
    val cycleCount: Int,
    val technology: String,
    val healthCode: Int
) {
    val chargeCounterMah: Float get() = if (chargeCounterUah > 0) chargeCounterUah / 1000f else 0f
    val chargeFullMah: Float get() = if (chargeFullUah > 0) chargeFullUah / 1000f else 0f
    val designCapacityMah: Float get() = if (designCapacityUah > 0) designCapacityUah / 1000f else 0f
    val healthPercent: Int
        get() = if (chargeFullUah > 0 && designCapacityUah > 0) {
            ((chargeFullUah.toDouble() / designCapacityUah.toDouble()) * 100.0).toInt().coerceIn(1, 100)
        } else {
            0
        }
}

object ToolboxKit {

    /** 统一特权 Shell 执行入口 */
    suspend fun execShell(cmd: String, log: Boolean = true): ShellResult =
        PrivilegeManager.exec(cmd, log)

    /** 统一功能错误日志输出：记录功能名与原始报错到日志页 */
    fun logFeatureError(featureName: String, rawError: String?) {
        val err = rawError?.takeIf { it.isNotBlank() } ?: "未知错误"
        PrivilegeManager.appendLog("[$featureName] 报错: $err")
    }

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

    @Suppress("DEPRECATION")
    private fun isAppOpAllowed(context: Context, op: String): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val mode = appOps.checkOpNoThrow(op, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** 检查并自动授予 UsageStats 权限 */
    suspend fun ensureUsageStatsPermission(context: Context): Boolean {
        if (isAppOpAllowed(context, AppOpsManager.OPSTR_GET_USAGE_STATS)) return true
        if (PrivilegeManager.state.value.mode.level >= PrivilegeMode.SHIZUKU.level) {
            execShell("appops set ${context.packageName} GET_USAGE_STATS allow")
            if (isAppOpAllowed(context, AppOpsManager.OPSTR_GET_USAGE_STATS)) return true
        }
        return false
    }

    /** 获取 SELinux 状态（带超时与直连回退，避免阻塞读取中） */
    suspend fun getSelinuxStatus(): String = withContext(Dispatchers.IO) {
        try {
            val direct = File("/sys/fs/selinux/enforce")
            if (direct.canRead()) {
                when (direct.readText().trim()) {
                    "1" -> return@withContext "Enforcing"
                    "0" -> return@withContext "Permissive"
                }
            }
        } catch (_: Exception) {
        }
        try {
            val proc = Runtime.getRuntime().exec(arrayOf("getenforce"))
            val out = proc.inputStream.bufferedReader().readText().trim()
            proc.waitFor()
            if (out.isNotBlank()) return@withContext out
        } catch (_: Exception) {
        }
        if (PrivilegeManager.state.value.mode.level >= PrivilegeMode.SHIZUKU.level) {
            val res = kotlinx.coroutines.withTimeoutOrNull(2500L) {
                execShell("getenforce 2>/dev/null || cat /sys/fs/selinux/enforce 2>/dev/null", log = false)
            }
            if (res != null && res.success && res.output.isNotBlank()) {
                return@withContext when (res.output.trim()) {
                    "1" -> "Enforcing"
                    "0" -> "Permissive"
                    else -> res.output.trim()
                }
            }
        }
        "未知"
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

    /** 读取当前系统定位 (GPS) 总开关状态 */
    fun isLocationEnabled(context: Context): Boolean {
        return try {
            val lm = context.getSystemService(android.location.LocationManager::class.java)
            lm.isLocationEnabled
        } catch (_: Exception) {
            false
        }
    }

    /** 开启或关闭系统定位 (GPS)：兼容 Android 11-17 cmd location 与 location_mode */
    suspend fun setLocationEnabled(context: Context, enabled: Boolean): Boolean {
        val stateStr = if (enabled) "true" else "false"
        val modeVal = if (enabled) "3" else "0"
        val cmdRes = execShell("cmd location set-location-enabled $stateStr", log = false)
        val putOk = putSecureSetting(context, "location_mode", modeVal)
        return cmdRes.success || putOk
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
        val activityCmd = "dumpsys activity activities | grep -E 'topResumedActivity=|mResumedActivity[:=]|ResumedActivity:' | head -n 1"
        val activityRes = execShell(activityCmd, log = false)
        if (activityRes.success && activityRes.output.isNotBlank()) {
            val match = Regex("([a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+)/").find(activityRes.output)
            if (match != null) return@withContext match.groupValues[1]
        }
        val winCmd = "dumpsys window | grep -E 'mCurrentFocus=|mFocusedApp=' | head -n 1"
        val winRes = execShell(winCmd, log = false)
        if (winRes.success && winRes.output.isNotBlank()) {
            val match = Regex("([a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+)/").find(winRes.output)
            if (match != null) return@withContext match.groupValues[1]
        }
        null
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

    @Volatile
    private var cachedDesignCapacityUah: Long = -1L
    @Volatile
    private var cachedChargeFullUah: Long = -1L
    @Volatile
    private var capacityRootProbed: Boolean = false

    private fun readSysfsLongDirect(vararg paths: String): Long {
        for (p in paths) {
            try {
                val f = File(p)
                if (f.canRead()) {
                    val v = f.readText().trim().toLongOrNull()
                    if (v != null && v != 0L) return v
                }
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    private fun normalizeCapacityUah(raw: Long): Long {
        if (raw <= 0L) return 0L
        return when {
            raw > 100_000L -> raw // already uAh (e.g. 5000000)
            raw in 1000L..25_000L -> raw * 1000L // mAh -> uAh
            else -> raw
        }
    }

    /** 读取完整电池快照（复用 BatteryManager + sysfs 回退，静态参数缓存以降低开销） */
    fun readBatterySnapshot(context: Context): BatterySnapshot {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.takeIf { it > 0 } ?: 100
        val pct = if (level >= 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 0

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isFull = status == BatteryManager.BATTERY_STATUS_FULL
        val isCharging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || isFull

        val sysfsTempRaw = readSysfsLongDirect("/sys/class/power_supply/battery/temp")
        val tempC = if (sysfsTempRaw > 0L) {
            when {
                sysfsTempRaw > 1000L -> sysfsTempRaw / 1000f
                sysfsTempRaw > 100L -> sysfsTempRaw / 10f
                else -> sysfsTempRaw.toFloat()
            }
        } else {
            (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        }

        val bm = context.getSystemService(BatteryManager::class.java)
        var rawUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (rawUa == 0 || rawUa == Int.MIN_VALUE) {
            rawUa = readSysfsLongDirect("/sys/class/power_supply/battery/current_now").toInt()
        }
        val mv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3800)?.let {
            if (it > 100_000) it / 1000 else it
        } ?: 3800

        val maAbs = if (abs(rawUa) > 10_000) abs(rawUa) / 1000f else abs(rawUa).toFloat()
        val signedMa = if (isCharging) maAbs else -maAbs
        val wattsAbs = (maAbs / 1000f) * (mv / 1000f)
        val signedWatts = if (isCharging) wattsAbs else -wattsAbs

        var chargeCounter = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        if (chargeCounter <= 0L || chargeCounter == Long.MIN_VALUE) {
            chargeCounter = normalizeCapacityUah(
                readSysfsLongDirect("/sys/class/power_supply/battery/charge_counter")
            )
        }
        val directFull = normalizeCapacityUah(
            readSysfsLongDirect(
                "/sys/class/power_supply/battery/charge_full",
                "/sys/class/power_supply/maxfg/charge_full",
                "/sys/class/power_supply/bms/charge_full",
                "/sys/class/power_supply/fg/charge_full"
            )
        )
        val chargeFull = if (directFull > 0L) directFull else cachedChargeFullUah.coerceAtLeast(0L)
        if (cachedDesignCapacityUah <= 0L) {
            var design = normalizeCapacityUah(
                readSysfsLongDirect(
                    "/sys/class/power_supply/battery/charge_full_design",
                    "/sys/class/power_supply/maxfg/charge_full_design",
                    "/sys/class/power_supply/bms/charge_full_design",
                    "/sys/class/power_supply/fg/charge_full_design"
                )
            )
            if (design <= 0L) {
                design = try {
                    val ppClass = Class.forName("com.android.internal.os.PowerProfile")
                    val pp = ppClass.getConstructor(Context::class.java).newInstance(context)
                    val capMah = (ppClass.getMethod("getBatteryCapacity").invoke(pp) as? Double) ?: 0.0
                    if (capMah > 500.0) (capMah * 1000.0).toLong() else 0L
                } catch (_: Exception) {
                    0L
                }
            }
            cachedDesignCapacityUah = design
        }

        var cycles = if (Build.VERSION.SDK_INT >= 34) {
            intent?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1) ?: -1
        } else {
            -1
        }
        if (cycles < 0) {
            val sysCycles = readSysfsLongDirect(
                "/sys/class/power_supply/battery/cycle_count",
                "/sys/class/power_supply/bms/cycle_count"
            )
            if (sysCycles > 0L) cycles = sysCycles.toInt()
        }

        val tech = intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY) ?: "Li-ion"
        val healthCode = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN

        return BatterySnapshot(
            level = pct,
            isCharging = isCharging,
            isFull = isFull,
            plugged = plugged,
            tempC = tempC,
            voltageMv = mv,
            currentMa = signedMa,
            powerW = signedWatts,
            chargeCounterUah = chargeCounter.coerceAtLeast(0L),
            chargeFullUah = chargeFull,
            designCapacityUah = cachedDesignCapacityUah.coerceAtLeast(0L),
            cycleCount = cycles.coerceAtLeast(0),
            technology = tech,
            healthCode = healthCode
        )
    }

    /** 读取电池温度(℃)与充放电功率(W) */
    fun readBatteryTempAndPower(context: Context): Pair<Float, Float> {
        val snap = readBatterySnapshot(context)
        return snap.tempC to snap.powerW
    }

    /** 通过特权 Shell 一次性探测满充/设计容量（适配 Pixel maxfg 等 SELinux 限制节点，结果缓存零卡顿） */
    suspend fun refreshBatteryCapacityWithRoot() = withContext(Dispatchers.IO) {
        if (capacityRootProbed && cachedChargeFullUah > 0L && cachedDesignCapacityUah > 0L) return@withContext
        if (PrivilegeManager.state.value.mode.level < PrivilegeMode.SHIZUKU.level) return@withContext
        capacityRootProbed = true
        val cmd = """
            for d in battery maxfg bms fg; do
              [ -f "/sys/class/power_supply/${'$'}d/charge_full" ] && echo "FULL:${'$'}(cat /sys/class/power_supply/${'$'}d/charge_full 2>/dev/null)"
              [ -f "/sys/class/power_supply/${'$'}d/charge_full_design" ] && echo "DESIGN:${'$'}(cat /sys/class/power_supply/${'$'}d/charge_full_design 2>/dev/null)"
            done
        """.trimIndent()
        val res = execShell(cmd, log = false)
        if (res.success) {
            val fullCandidates = mutableListOf<Long>()
            val designCandidates = mutableListOf<Long>()
            res.output.lines().forEach { raw ->
                val line = raw.trim()
                if (line.startsWith("FULL:")) {
                    val v = normalizeCapacityUah(line.removePrefix("FULL:").trim().toLongOrNull() ?: 0L)
                    if (v in 500_000L..15_000_000L) fullCandidates.add(v)
                } else if (line.startsWith("DESIGN:")) {
                    val v = normalizeCapacityUah(line.removePrefix("DESIGN:").trim().toLongOrNull() ?: 0L)
                    if (v in 500_000L..15_000_000L) designCandidates.add(v)
                }
            }
            if (cachedDesignCapacityUah <= 0L && designCandidates.isNotEmpty()) {
                cachedDesignCapacityUah = designCandidates.maxOrNull() ?: 0L
            }
            if (fullCandidates.isNotEmpty()) {
                val designRef = cachedDesignCapacityUah
                val bestFull = if (designRef > 500_000L) {
                    fullCandidates.firstOrNull { it >= (designRef * 0.4).toLong() && it <= (designRef * 1.15).toLong() }
                } else {
                    fullCandidates.maxOrNull()
                }
                if (bestFull != null && bestFull > 500_000L) {
                    cachedChargeFullUah = bestFull
                }
            }
        }
        if (cachedDesignCapacityUah <= 0L) {
            val ds = execShell("dumpsys batterystats | grep -m1 'Capacity:'", log = false)
            Regex("Capacity:\\s*([0-9]+)").find(ds.output)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { cap ->
                if (cap > 500L) cachedDesignCapacityUah = cap * 1000L
            }
        }
    }

    /** 读取系统深度睡眠时长与总运行时间（毫秒，零轮询开销） */
    fun readDeepSleepStats(): Pair<Long, Long> {
        val elapsed = SystemClock.elapsedRealtime().coerceAtLeast(1L)
        val uptime = SystemClock.uptimeMillis().coerceIn(0L, elapsed)
        val deepSleep = (elapsed - uptime).coerceAtLeast(0L)
        return deepSleep to elapsed
    }

    /** 统一精简时长格式化 */
    fun formatDurationShort(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return when {
            hours > 0L -> "${hours}时 ${mins}分"
            mins > 0L -> "${mins}分 ${secs}秒"
            else -> "${secs}秒"
        }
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


    class AppSelectorHandle(
        private val reloadAction: () -> Unit,
        private val refilterAction: () -> Unit
    ) {
        fun reload() = reloadAction()
        fun refilter() = refilterAction()
    }

    /** 全局可复用应用选择列表绑定（支持搜索、下拉刷新、进度条与自定义过滤） */
    fun setupAppSelector(
        context: Context,
        scope: CoroutineScope,
        recyclerView: RecyclerView,
        searchInput: EditText? = null,
        swipeRefresh: SwipeRefreshLayout? = null,
        progressBar: View? = null,
        baseFilter: (AppInfoItem) -> Boolean = { true },
        onAppClick: (AppInfoItem) -> Unit
    ): AppSelectorHandle {
        if (recyclerView.layoutManager == null) {
            recyclerView.layoutManager = LinearLayoutManager(context)
        }
        val adapter = AppAdapter(context.packageManager, scope, onAppClick)
        recyclerView.adapter = adapter
        var allApps: List<AppInfoItem> = emptyList()

        fun applyFilter() {
            val query = searchInput?.text?.toString()?.trim()?.lowercase().orEmpty()
            val filtered = allApps.filter { app ->
                val matchQuery = query.isEmpty() ||
                    app.appName.lowercase().contains(query) ||
                    app.packageName.lowercase().contains(query)
                baseFilter(app) && matchQuery
            }
            adapter.submitList(filtered)
        }

        fun reload(forceRefresh: Boolean = true) {
            if (swipeRefresh?.isRefreshing != true) {
                progressBar?.visibility = View.VISIBLE
            }
            scope.launch {
                allApps = AppManagerHelper.loadApps(context, forceRefresh = forceRefresh)
                progressBar?.visibility = View.GONE
                swipeRefresh?.isRefreshing = false
                applyFilter()
            }
        }

        searchInput?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        swipeRefresh?.setOnRefreshListener { reload(forceRefresh = true) }
        val cached = AppManagerHelper.cachedApps
        if (cached.isNotEmpty()) {
            allApps = cached
            applyFilter()
        } else {
            reload(forceRefresh = false)
        }
        return AppSelectorHandle({ reload(forceRefresh = true) }, ::applyFilter)
    }

    /** 全局可复用应用选择弹窗 */
    fun showAppPickerDialog(
        context: Context,
        scope: CoroutineScope,
        title: String = "选择应用",
        baseFilter: (AppInfoItem) -> Boolean = { !it.isSystem },
        onAppSelected: (AppInfoItem) -> Unit
    ) {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 0)
        }
        val etSearch = EditText(context).apply {
            hint = "搜索应用名或包名"
            setPadding(24, 20, 24, 20)
        }
        val swipeRefresh = SwipeRefreshLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (context.resources.displayMetrics.heightPixels * 0.55f).toInt()
            )
        }
        val rv = RecyclerView(context)
        swipeRefresh.addView(rv)
        container.addView(etSearch)
        container.addView(swipeRefresh)

        lateinit var dialog: androidx.appcompat.app.AlertDialog
        setupAppSelector(
            context = context,
            scope = scope,
            recyclerView = rv,
            searchInput = etSearch,
            swipeRefresh = swipeRefresh,
            baseFilter = baseFilter
        ) { app ->
            dialog.dismiss()
            onAppSelected(app)
        }

        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(container)
            .setNegativeButton("取消", null)
            .show()
    }
}
