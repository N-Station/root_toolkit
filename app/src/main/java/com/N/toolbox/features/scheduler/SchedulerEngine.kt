package com.N.toolbox.features.scheduler

import android.content.Context
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ToolboxKit
import org.json.JSONArray
import org.json.JSONObject

enum class SchedulerMode(val label: String, val key: String) {
    DEFAULT("默认", "default"),
    POWERSAVE("省电", "powersave"),
    BALANCE("均衡", "balance"),
    PERFORMANCE("性能", "performance"),
    FAST("极速", "fast");

    companion object {
        fun fromKey(key: String): SchedulerMode =
            entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

data class ModuleScanResult(
    val modules: List<String>,
    val hasUperf: Boolean,
    val hasPowerCfg: Boolean
) {
    val hasAnyExternal: Boolean get() = hasUperf || hasPowerCfg || modules.isNotEmpty()
}

data class ModeFreqProfile(
    val governor: String = "",
    val cpuMaxFreqs: Map<String, String> = emptyMap(),
    val gpuMaxFreq: String = ""
)

data class AppSceneRule(
    val packageName: String,
    val appName: String,
    val mode: SchedulerMode = SchedulerMode.DEFAULT,
    val disableAutoBrightness: Boolean = false,
    val autoEnableGps: Boolean = false
)

object SchedulerEngine {
    private const val PREFS = "scheduler_engine_prefs"
    private const val KEY_BUILTIN_ENABLED = "builtin_scheduler_enabled"
    private const val KEY_APP_RULES = "app_scene_rules"
    private const val KEY_LAST_MODE = "last_applied_mode"

    fun getLastAppliedMode(context: Context): SchedulerMode {
        val key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST_MODE, SchedulerMode.DEFAULT.key) ?: SchedulerMode.DEFAULT.key
        return SchedulerMode.fromKey(key)
    }

    fun isBuiltInEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_BUILTIN_ENABLED, false)

    fun setBuiltInEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BUILTIN_ENABLED, enabled)
            .apply()
    }

    fun getModeProfile(context: Context, mode: SchedulerMode): ModeFreqProfile {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("profile_${mode.key}", null) ?: return ModeFreqProfile()
        return try {
            val obj = JSONObject(raw)
            val cpuMap = mutableMapOf<String, String>()
            val cpuObj = obj.optJSONObject("cpuMaxFreqs")
            if (cpuObj != null) {
                cpuObj.keys().forEach { k -> cpuMap[k] = cpuObj.optString(k) }
            }
            ModeFreqProfile(
                governor = obj.optString("governor", ""),
                cpuMaxFreqs = cpuMap,
                gpuMaxFreq = obj.optString("gpuMaxFreq", "")
            )
        } catch (_: Exception) {
            ModeFreqProfile()
        }
    }

    fun saveModeProfile(context: Context, mode: SchedulerMode, profile: ModeFreqProfile) {
        val obj = JSONObject().apply {
            put("governor", profile.governor)
            put("gpuMaxFreq", profile.gpuMaxFreq)
            put("cpuMaxFreqs", JSONObject(profile.cpuMaxFreqs))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("profile_${mode.key}", obj.toString())
            .apply()
    }

    fun exportAppRulesJson(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_APP_RULES, "[]") ?: "[]"

    fun saveAppRulesJson(context: Context, json: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APP_RULES, json)
            .commit()
    }

    fun parseAppRulesJson(raw: String): List<AppSceneRule> {
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                AppSceneRule(
                    packageName = o.getString("packageName"),
                    appName = o.optString("appName", o.getString("packageName")),
                    mode = SchedulerMode.fromKey(o.optString("mode", "default")),
                    disableAutoBrightness = o.optBoolean("disableAutoBrightness", false),
                    autoEnableGps = o.optBoolean("autoEnableGps", false)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getAppRules(context: Context): List<AppSceneRule> =
        parseAppRulesJson(exportAppRulesJson(context))

    fun upsertAppRule(context: Context, rule: AppSceneRule) {
        val list = getAppRules(context).toMutableList()
        list.removeAll { it.packageName == rule.packageName }
        if (rule.mode != SchedulerMode.DEFAULT || rule.disableAutoBrightness || rule.autoEnableGps) {
            list.add(0, rule)
        }
        saveAppRules(context, list)
    }

    fun removeAppRule(context: Context, packageName: String) {
        val list = getAppRules(context).filterNot { it.packageName == packageName }
        saveAppRules(context, list)
    }

    private fun saveAppRules(context: Context, rules: List<AppSceneRule>) {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("packageName", r.packageName)
                    put("appName", r.appName)
                    put("mode", r.mode.key)
                    put("disableAutoBrightness", r.disableAutoBrightness)
                    put("autoEnableGps", r.autoEnableGps)
                }
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APP_RULES, arr.toString())
            .apply()
    }

    suspend fun detectModules(): ModuleScanResult {
        val scanCmd = """
            for m in /data/adb/modules/*; do
              [ -d "${'$'}m" ] || continue
              [ -f "${'$'}m/disable" ] && continue
              id=${'$'}(basename "${'$'}m")
              case "${'$'}id" in
                *uperf*|*fas*|*scene*|*yc*|*sched*|*opt*|*perf*|*kernel*|*thermal*)
                  name=${'$'}(grep -m1 '^name=' "${'$'}m/module.prop" 2>/dev/null | cut -d= -f2-)
                  echo "${'$'}id|${'$'}name"
                ;;
              esac
            done
            [ -x /data/powercfg.sh ] && echo "powercfg|/data/powercfg.sh"
        """.trimIndent()
        val scanRes = PrivilegeManager.exec(scanCmd, log = false)
        val lines = scanRes.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return ModuleScanResult(
            modules = lines,
            hasUperf = lines.any { it.contains("uperf", ignoreCase = true) },
            hasPowerCfg = lines.any { it.startsWith("powercfg|") }
        )
    }

    suspend fun applyMode(
        context: Context,
        mode: SchedulerMode,
        scan: ModuleScanResult? = null
    ): Boolean {
        if (mode == SchedulerMode.DEFAULT) return true
        val detected = scan ?: detectModules()
        val cmds = mutableListOf<String>()

        if (detected.hasUperf) {
            cmds += "for f in /sdcard/Android/yc/uperf/cur_powermode.txt /data/adb/modules/uperfgt/cur_powermode.txt /data/adb/modules/uperf/cur_powermode.txt; do [ -f \"\$f\" ] && echo \"${mode.key}\" > \"\$f\"; done"
        }
        if (detected.hasPowerCfg) {
            cmds += "sh /data/powercfg.sh ${mode.key}"
        }

        if (!detected.hasUperf && !detected.hasPowerCfg) {
            if (!isBuiltInEnabled(context)) return false
            val profile = getModeProfile(context, mode)
            val fallbackGov = profile.governor.ifBlank {
                when (mode) {
                    SchedulerMode.POWERSAVE -> "powersave"
                    SchedulerMode.FAST -> "performance"
                    else -> "schedutil"
                }
            }
            cmds += "for g in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor; do [ -w \"\$g\" ] && echo \"$fallbackGov\" > \"\$g\" 2>/dev/null || true; done"
            profile.cpuMaxFreqs.forEach { (policy, maxFreq) ->
                if (maxFreq.isNotBlank()) {
                    cmds += "echo \"$maxFreq\" > /sys/devices/system/cpu/cpufreq/$policy/scaling_max_freq 2>/dev/null || true"
                }
            }
            if (profile.gpuMaxFreq.isNotBlank()) {
                cmds += "echo \"${profile.gpuMaxFreq}\" > /sys/class/kgsl/kgsl-3d0/devfreq/max_freq 2>/dev/null || true"
            }
        }

        val powerMode = if (mode == SchedulerMode.POWERSAVE) "1" else "0"
        cmds += "cmd power set-mode $powerMode"

        val ok = ToolboxKit.execShell(cmds.joinToString("; ")).success
        if (ok) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_MODE, mode.key)
                .apply()
        }
        return ok
    }
}
