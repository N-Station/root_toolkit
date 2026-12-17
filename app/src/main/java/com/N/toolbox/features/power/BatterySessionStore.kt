package com.N.toolbox.features.power

import android.content.Context
import com.N.toolbox.core.BatterySnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

data class BatterySample(
    val ts: Long,
    val level: Int,
    val tempC: Float,
    val currentMa: Float,
    val powerW: Float,
    val voltageMv: Int,
    val isCharging: Boolean,
    val screenOn: Boolean
)

data class BatterySession(
    val startTs: Long,
    val endTs: Long,
    val isCharging: Boolean,
    val startLevel: Int,
    val endLevel: Int,
    val deltaMah: Float,
    val screenOnMs: Long,
    val screenOffMs: Long,
    val screenOnMah: Float,
    val screenOffMah: Float,
    val avgPowerW: Float,
    val peakPowerW: Float,
    val peakTempC: Float,
    val estimatedCapacityMah: Int
) {
    val durationMs: Long get() = (endTs - startTs).coerceAtLeast(0L)
    val deltaLevel: Int get() = endLevel - startLevel
}

data class DailyBatteryStat(
    val dateKey: String,
    val chargedPct: Int,
    val dischargedPct: Int,
    val consumedMah: Float,
    val chargedMah: Float,
    val screenOnMs: Long,
    val sessions: Int,
    val hourlyDrainMah: FloatArray
)

data class ActiveSessionSnapshot(
    val isCharging: Boolean,
    val startTs: Long,
    val startLevel: Int,
    val currentLevel: Int,
    val deltaMah: Float,
    val screenOnMs: Long,
    val screenOffMs: Long,
    val screenOnMah: Float,
    val screenOffMah: Float,
    val peakPowerW: Float,
    val peakTempC: Float,
    val powerSumW: Double,
    val sampleCount: Int
)

/**
 * 原子化电池历史、充放电会话与每日统计持久化存储（轻量 JSON，零数据库依赖）
 */
object BatterySessionStore {
    private const val FILE_NAME = "battery_power_store.json"
    private const val PREFS_NAME = "battery_power_prefs"
    const val KEY_TEMP_ALERT_ENABLED = "temp_alert_enabled"
    const val KEY_TEMP_ALERT_THRESHOLD = "temp_alert_threshold"
    const val KEY_TEMP_ALERT_LOW = "temp_alert_low_threshold"

    private const val MAX_RETENTION_MS = 7L * 24L * 3600_000L
    private const val MAX_SAMPLES = 1200
    private const val MAX_SESSIONS = 60
    private const val MAX_DAYS = 7

    private val lock = Any()
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private var loaded = false
    private val samples = mutableListOf<BatterySample>()
    private val sessions = mutableListOf<BatterySession>()
    private val dailyMap = linkedMapOf<String, DailyBatteryStat>()

    // Active session tracking state (:bg process)
    private var active: ActiveSessionSnapshot? = null
    private var lastTickTs: Long = 0L
    private var lastScreenOn: Boolean = true
    private var lastSampleSavedTs: Long = 0L
    private var lastDiskFlushTs: Long = 0L
    private var lastLevel: Int = -1

    fun trimMemory() {
        synchronized(lock) {
            if (samples.size > 400) {
                val drop = samples.size - 400
                samples.subList(0, drop).clear()
            }
        }
    }

    fun isTempAlertEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_TEMP_ALERT_ENABLED, false)

    fun setTempAlertEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TEMP_ALERT_ENABLED, enabled)
            .commit()
    }

    fun getTempAlertThreshold(context: Context): Float =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_TEMP_ALERT_THRESHOLD, 40.0f)
            .coerceIn(11.0f, 50.0f)

    fun setTempAlertThreshold(context: Context, thresholdC: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_TEMP_ALERT_THRESHOLD, thresholdC.coerceIn(11.0f, 50.0f))
            .commit()
    }

    fun getTempAlertLowThreshold(context: Context): Float =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_TEMP_ALERT_LOW, 15.0f)
            .coerceIn(10.0f, 49.0f)

    fun setTempAlertLowThreshold(context: Context, thresholdC: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_TEMP_ALERT_LOW, thresholdC.coerceIn(10.0f, 49.0f))
            .commit()
    }

    fun setTempAlertRange(context: Context, lowC: Float, highC: Float) {
        val safeLow = lowC.coerceIn(10.0f, 49.0f)
        val safeHigh = highC.coerceIn(safeLow + 1.0f, 50.0f)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_TEMP_ALERT_LOW, safeLow)
            .putFloat(KEY_TEMP_ALERT_THRESHOLD, safeHigh)
            .commit()
    }

    /** 记录一次采样并推进当前会话状态（由 :bg 进程调用） */
    fun recordSample(context: Context, snap: BatterySnapshot, screenOn: Boolean, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            ensureLoadedLocked(context)
            val prev = active
            val dtMs = if (lastTickTs > 0L && now > lastTickTs) (now - lastTickTs).coerceAtMost(300_000L) else 0L
            val dtHours = dtMs / 3_600_000.0
            val deltaMahStep = (abs(snap.currentMa) * dtHours).toFloat()

            var shouldFlush = false

            if (prev == null) {
                active = ActiveSessionSnapshot(
                    isCharging = snap.isCharging,
                    startTs = now,
                    startLevel = snap.level,
                    currentLevel = snap.level,
                    deltaMah = 0f,
                    screenOnMs = 0L,
                    screenOffMs = 0L,
                    screenOnMah = 0f,
                    screenOffMah = 0f,
                    peakPowerW = abs(snap.powerW),
                    peakTempC = snap.tempC,
                    powerSumW = abs(snap.powerW).toDouble(),
                    sampleCount = 1
                )
                shouldFlush = true
            } else if (prev.isCharging != snap.isCharging) {
                // Close previous session if meaningful (>= 30s or level changed)
                val dur = now - prev.startTs
                if (dur >= 30_000L || prev.currentLevel != prev.startLevel) {
                    val deltaPct = abs(prev.currentLevel - prev.startLevel)
                    val estCap = if (prev.isCharging && deltaPct >= 15 && prev.deltaMah > 200f) {
                        ((prev.deltaMah / deltaPct.toFloat()) * 100f).toInt().coerceIn(1500, 12000)
                    } else {
                        0
                    }
                    val closed = BatterySession(
                        startTs = prev.startTs,
                        endTs = now,
                        isCharging = prev.isCharging,
                        startLevel = prev.startLevel,
                        endLevel = prev.currentLevel,
                        deltaMah = prev.deltaMah,
                        screenOnMs = prev.screenOnMs,
                        screenOffMs = prev.screenOffMs,
                        screenOnMah = prev.screenOnMah,
                        screenOffMah = prev.screenOffMah,
                        avgPowerW = if (prev.sampleCount > 0) (prev.powerSumW / prev.sampleCount).toFloat() else 0f,
                        peakPowerW = prev.peakPowerW,
                        peakTempC = prev.peakTempC,
                        estimatedCapacityMah = estCap
                    )
                    sessions.add(0, closed)
                    trimRetentionLocked(now)
                    incrementDailySessionsLocked(now)
                }
                active = ActiveSessionSnapshot(
                    isCharging = snap.isCharging,
                    startTs = now,
                    startLevel = snap.level,
                    currentLevel = snap.level,
                    deltaMah = 0f,
                    screenOnMs = 0L,
                    screenOffMs = 0L,
                    screenOnMah = 0f,
                    screenOffMah = 0f,
                    peakPowerW = abs(snap.powerW),
                    peakTempC = snap.tempC,
                    powerSumW = abs(snap.powerW).toDouble(),
                    sampleCount = 1
                )
                shouldFlush = true
            } else {
                val addOnMs = if (lastScreenOn) dtMs else 0L
                val addOffMs = if (!lastScreenOn) dtMs else 0L
                val addOnMah = if (lastScreenOn) deltaMahStep else 0f
                val addOffMah = if (!lastScreenOn) deltaMahStep else 0f
                active = prev.copy(
                    currentLevel = snap.level,
                    deltaMah = prev.deltaMah + deltaMahStep,
                    screenOnMs = prev.screenOnMs + addOnMs,
                    screenOffMs = prev.screenOffMs + addOffMs,
                    screenOnMah = prev.screenOnMah + addOnMah,
                    screenOffMah = prev.screenOffMah + addOffMah,
                    peakPowerW = maxOf(prev.peakPowerW, abs(snap.powerW)),
                    peakTempC = maxOf(prev.peakTempC, snap.tempC),
                    powerSumW = prev.powerSumW + abs(snap.powerW).toDouble(),
                    sampleCount = prev.sampleCount + 1
                )
                updateDailyStatsLocked(now, snap, deltaMahStep, addOnMs, prev.currentLevel)
            }

            // Append to 7d sample ring buffer at most every 30s or on level/charging change
            val levelChanged = lastLevel >= 0 && lastLevel != snap.level
            if (samples.isEmpty() || now - lastSampleSavedTs >= 60_000L || levelChanged) {
                samples.add(
                    BatterySample(
                        ts = now,
                        level = snap.level,
                        tempC = snap.tempC,
                        currentMa = snap.currentMa,
                        powerW = snap.powerW,
                        voltageMv = snap.voltageMv,
                        isCharging = snap.isCharging,
                        screenOn = screenOn
                    )
                )
                lastSampleSavedTs = now
                val cutoff = now - MAX_RETENTION_MS
                while (samples.size > MAX_SAMPLES || (samples.size > 2 && samples.first().ts < cutoff)) {
                    samples.removeAt(0)
                }
            }

            lastTickTs = now
            lastScreenOn = screenOn
            lastLevel = snap.level

            if (shouldFlush || levelChanged || now - lastDiskFlushTs >= 180_000L) {
                saveLocked(context)
                lastDiskFlushTs = now
            }
        }
    }

    /** 屏幕亮灭事件即时结算，零轮询损耗 */
    fun onScreenStateChanged(context: Context, screenOn: Boolean, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            ensureLoadedLocked(context)
            val prev = active ?: return
            if (lastTickTs > 0L && now > lastTickTs) {
                val dtMs = (now - lastTickTs).coerceAtMost(3600_000L)
                active = if (lastScreenOn) {
                    prev.copy(screenOnMs = prev.screenOnMs + dtMs)
                } else {
                    prev.copy(screenOffMs = prev.screenOffMs + dtMs)
                }
            }
            lastTickTs = now
            lastScreenOn = screenOn
        }
    }

    /** UI 进程读取最新持久化快照 */
    fun loadSnapshot(context: Context): StoreSnapshot {
        synchronized(lock) {
            loadFromDiskLocked(context)
            trimRetentionLocked()
            return StoreSnapshot(
                samples = samples.toList(),
                sessions = sessions.toList(),
                dailyStats = dailyMap.values.toList(),
                activeSession = active
            )
        }
    }

    data class StoreSnapshot(
        val samples: List<BatterySample>,
        val sessions: List<BatterySession>,
        val dailyStats: List<DailyBatteryStat>,
        val activeSession: ActiveSessionSnapshot?
    )

    private fun updateDailyStatsLocked(
        now: Long,
        snap: BatterySnapshot,
        deltaMahStep: Float,
        addOnMs: Long,
        prevLevel: Int
    ) {
        val key = dateFmt.format(Date(now))
        val cur = dailyMap[key] ?: DailyBatteryStat(key, 0, 0, 0f, 0f, 0L, 0, FloatArray(24))
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
        val deltaLvl = snap.level - prevLevel
        val chargedAdd = if (deltaLvl > 0) deltaLvl else 0
        val dischargedAdd = if (deltaLvl < 0) -deltaLvl else 0
        val hourly = cur.hourlyDrainMah.copyOf()
        if (!snap.isCharging && deltaMahStep > 0f) {
            hourly[hour] += deltaMahStep
        }
        dailyMap[key] = cur.copy(
            chargedPct = cur.chargedPct + chargedAdd,
            dischargedPct = cur.dischargedPct + dischargedAdd,
            consumedMah = cur.consumedMah + if (!snap.isCharging) deltaMahStep else 0f,
            chargedMah = cur.chargedMah + if (snap.isCharging) deltaMahStep else 0f,
            screenOnMs = cur.screenOnMs + addOnMs,
            hourlyDrainMah = hourly
        )
        trimDailyMapLocked()
    }

    private fun incrementDailySessionsLocked(now: Long) {
        val key = dateFmt.format(Date(now))
        val cur = dailyMap[key] ?: DailyBatteryStat(key, 0, 0, 0f, 0f, 0L, 0, FloatArray(24))
        dailyMap[key] = cur.copy(sessions = cur.sessions + 1)
        trimDailyMapLocked()
    }

    private fun trimDailyMapLocked(now: Long = System.currentTimeMillis()) {
        val cutoffKey = dateFmt.format(Date(now - (MAX_DAYS - 1L) * 24L * 3600_000L))
        val expired = dailyMap.keys.filter { it < cutoffKey }
        expired.forEach { dailyMap.remove(it) }
        while (dailyMap.size > MAX_DAYS) {
            val firstKey = dailyMap.keys.firstOrNull() ?: break
            dailyMap.remove(firstKey)
        }
    }

    private fun trimRetentionLocked(now: Long = System.currentTimeMillis()) {
        val cutoff = now - MAX_RETENTION_MS
        samples.removeAll { it.ts < cutoff }
        while (samples.size > MAX_SAMPLES) samples.removeAt(0)
        sessions.removeAll { it.endTs < cutoff }
        while (sessions.size > MAX_SESSIONS) sessions.removeAt(sessions.lastIndex)
        trimDailyMapLocked(now)
    }

    private fun ensureLoadedLocked(context: Context) {
        if (!loaded) {
            loadFromDiskLocked(context)
            loaded = true
        }
    }

    private fun loadFromDiskLocked(context: Context) {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            samples.clear()
            val sArr = root.optJSONArray("samples")
            if (sArr != null) {
                for (i in 0 until sArr.length()) {
                    val o = sArr.getJSONObject(i)
                    samples.add(
                        BatterySample(
                            ts = o.optLong("ts"),
                            level = o.optInt("lvl"),
                            tempC = o.optDouble("t").toFloat(),
                            currentMa = o.optDouble("ma").toFloat(),
                            powerW = o.optDouble("w").toFloat(),
                            voltageMv = o.optInt("mv"),
                            isCharging = o.optBoolean("chg"),
                            screenOn = o.optBoolean("on", true)
                        )
                    )
                }
            }
            sessions.clear()
            val sesArr = root.optJSONArray("sessions")
            if (sesArr != null) {
                for (i in 0 until sesArr.length()) {
                    val o = sesArr.getJSONObject(i)
                    sessions.add(
                        BatterySession(
                            startTs = o.optLong("st"),
                            endTs = o.optLong("et"),
                            isCharging = o.optBoolean("chg"),
                            startLevel = o.optInt("sl"),
                            endLevel = o.optInt("el"),
                            deltaMah = o.optDouble("dm").toFloat(),
                            screenOnMs = o.optLong("onMs"),
                            screenOffMs = o.optLong("offMs"),
                            screenOnMah = o.optDouble("onM").toFloat(),
                            screenOffMah = o.optDouble("offM").toFloat(),
                            avgPowerW = o.optDouble("aw").toFloat(),
                            peakPowerW = o.optDouble("pw").toFloat(),
                            peakTempC = o.optDouble("pt").toFloat(),
                            estimatedCapacityMah = o.optInt("ec")
                        )
                    )
                }
            }
            dailyMap.clear()
            val dArr = root.optJSONArray("daily")
            if (dArr != null) {
                for (i in 0 until dArr.length()) {
                    val o = dArr.getJSONObject(i)
                    val hArr = o.optJSONArray("hr")
                    val hourly = FloatArray(24)
                    if (hArr != null) {
                        for (h in 0 until minOf(24, hArr.length())) {
                            hourly[h] = hArr.optDouble(h, 0.0).toFloat()
                        }
                    }
                    val key = o.optString("k")
                    if (key.isNotBlank()) {
                        dailyMap[key] = DailyBatteryStat(
                            dateKey = key,
                            chargedPct = o.optInt("cp"),
                            dischargedPct = o.optInt("dp"),
                            consumedMah = o.optDouble("cm").toFloat(),
                            chargedMah = o.optDouble("gm").toFloat(),
                            screenOnMs = o.optLong("onMs"),
                            sessions = o.optInt("sc"),
                            hourlyDrainMah = hourly
                        )
                    }
                }
            }
            val aObj = root.optJSONObject("active")
            active = if (aObj != null) {
                ActiveSessionSnapshot(
                    isCharging = aObj.optBoolean("chg"),
                    startTs = aObj.optLong("st"),
                    startLevel = aObj.optInt("sl"),
                    currentLevel = aObj.optInt("cl"),
                    deltaMah = aObj.optDouble("dm").toFloat(),
                    screenOnMs = aObj.optLong("onMs"),
                    screenOffMs = aObj.optLong("offMs"),
                    screenOnMah = aObj.optDouble("onM").toFloat(),
                    screenOffMah = aObj.optDouble("offM").toFloat(),
                    peakPowerW = aObj.optDouble("pw").toFloat(),
                    peakTempC = aObj.optDouble("pt").toFloat(),
                    powerSumW = aObj.optDouble("ps"),
                    sampleCount = aObj.optInt("cnt", 1)
                )
            } else {
                null
            }
        }
    }

    private fun saveLocked(context: Context) {
        trimRetentionLocked()
        runCatching {
            val root = JSONObject()
            val sArr = JSONArray()
            samples.forEach { s ->
                sArr.put(
                    JSONObject()
                        .put("ts", s.ts)
                        .put("lvl", s.level)
                        .put("t", s.tempC)
                        .put("ma", s.currentMa)
                        .put("w", s.powerW)
                        .put("mv", s.voltageMv)
                        .put("chg", s.isCharging)
                        .put("on", s.screenOn)
                )
            }
            root.put("samples", sArr)

            val sesArr = JSONArray()
            sessions.forEach { s ->
                sesArr.put(
                    JSONObject()
                        .put("st", s.startTs)
                        .put("et", s.endTs)
                        .put("chg", s.isCharging)
                        .put("sl", s.startLevel)
                        .put("el", s.endLevel)
                        .put("dm", s.deltaMah)
                        .put("onMs", s.screenOnMs)
                        .put("offMs", s.screenOffMs)
                        .put("onM", s.screenOnMah)
                        .put("offM", s.screenOffMah)
                        .put("aw", s.avgPowerW)
                        .put("pw", s.peakPowerW)
                        .put("pt", s.peakTempC)
                        .put("ec", s.estimatedCapacityMah)
                )
            }
            root.put("sessions", sesArr)

            val dArr = JSONArray()
            dailyMap.values.forEach { d ->
                val hArr = JSONArray()
                d.hourlyDrainMah.forEach { hArr.put(it.toDouble()) }
                dArr.put(
                    JSONObject()
                        .put("k", d.dateKey)
                        .put("cp", d.chargedPct)
                        .put("dp", d.dischargedPct)
                        .put("cm", d.consumedMah)
                        .put("gm", d.chargedMah)
                        .put("onMs", d.screenOnMs)
                        .put("sc", d.sessions)
                        .put("hr", hArr)
                )
            }
            root.put("daily", dArr)

            active?.let { a ->
                root.put(
                    "active",
                    JSONObject()
                        .put("chg", a.isCharging)
                        .put("st", a.startTs)
                        .put("sl", a.startLevel)
                        .put("cl", a.currentLevel)
                        .put("dm", a.deltaMah)
                        .put("onMs", a.screenOnMs)
                        .put("offMs", a.screenOffMs)
                        .put("onM", a.screenOnMah)
                        .put("offM", a.screenOffMah)
                        .put("pw", a.peakPowerW)
                        .put("pt", a.peakTempC)
                        .put("ps", a.powerSumW)
                        .put("cnt", a.sampleCount)
                )
            }

            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            val dest = File(context.filesDir, FILE_NAME)
            tmp.writeText(root.toString())
            tmp.renameTo(dest)
        }
    }
}
