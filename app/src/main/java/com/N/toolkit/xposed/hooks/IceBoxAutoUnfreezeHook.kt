package com.N.toolkit.xposed.hooks

import android.app.AlarmManager
import android.app.AndroidAppHelper
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import com.N.toolkit.xposed.XposedConfigReader
import com.N.toolkit.xposed.XposedConfigSnapshot
import com.N.toolkit.xposed.XposedHookModule
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap

/**
 * 冰箱自动解冻/回冻 Hook（完全解耦，直接通过 XposedConfigReader 与主进程通信，零外部文件）。
 * 使用 AlarmManager ELAPSED_REALTIME_WAKEUP 确保熄屏休眠期间计时与回冻照常执行。
 */
class IceBoxAutoUnfreezeHook : XposedHookModule {

    override val id: String = HOOK_ID
    override val displayName: String = "冰箱自动解冻回冻"
    override val description: String = "拦截被冻结应用的启动调用，临时解冻并在退后台或熄屏后自动回冻"
    override val targetPackages: Set<String> = setOf("android")
    override val defaultEnabled: Boolean = true
    override val dynamicToggle: Boolean = true

    override fun onLoadPackage(
        lpparam: XC_LoadPackage.LoadPackageParam,
        config: XposedConfigSnapshot
    ) {
        try {
            val activityStarterClass = XposedHelpers.findClass(
                "com.android.server.wm.ActivityStarter",
                lpparam.classLoader
            )
            XposedBridge.hookAllMethods(
                activityStarterClass,
                "execute",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val liveCfg = XposedConfigReader.readSnapshot()
                        val autoUnfreeze = liveCfg.getBoolean(KEY_AUTO_UNFREEZE_ENABLED, DEFAULT_AUTO_UNFREEZE_ENABLED)
                        val autoRefreeze = liveCfg.isHookEnabled(HOOK_ID, defaultEnabled)
                        if (!autoUnfreeze && !autoRefreeze) return
                        if (liveCfg.iceboxPackages.isEmpty()) return

                        val targetPkg = extractTargetPackage(param) ?: return
                        if (targetPkg !in liveCfg.iceboxPackages) return

                        handleTargetLaunch(targetPkg, liveCfg, autoUnfreeze, autoRefreeze)
                    }
                }
            )
            XposedBridge.log("$LOG_PREFIX 已挂载 ActivityStarter 拦截器")
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 挂载失败 -> ${t.message}")
        }
    }

    private fun extractTargetPackage(param: XC_MethodHook.MethodHookParam): String? {
        param.args?.forEach { arg ->
            when (arg) {
                is Intent -> {
                    val pkg = arg.component?.packageName ?: arg.`package`
                    if (!pkg.isNullOrEmpty()) return pkg
                }
                is ActivityInfo -> {
                    if (!arg.packageName.isNullOrEmpty()) return arg.packageName
                }
            }
        }
        return try {
            val instance = param.thisObject ?: return null
            val reqField = instance.javaClass.getDeclaredField("mRequest").apply { isAccessible = true }
            val req = reqField.get(instance) ?: return null
            val intentField = req.javaClass.getDeclaredField("intent").apply { isAccessible = true }
            val intent = intentField.get(req) as? Intent ?: return null
            intent.component?.packageName ?: intent.`package`
        } catch (_: Throwable) {
            null
        }
    }

    private fun handleTargetLaunch(
        pkg: String,
        cfg: XposedConfigSnapshot,
        autoUnfreeze: Boolean,
        autoRefreeze: Boolean
    ) {
        val now = System.currentTimeMillis()
        val debounceMs = cfg.getLong(KEY_DEBOUNCE_MS, DEFAULT_DEBOUNCE_MS, min = 500L, max = 60_000L)
        val lastTime = recentUnfreezeTime[pkg] ?: 0L
        if (now - lastTime < debounceMs) return

        val freezeDelaySec = cfg.getLong(KEY_FREEZE_DELAY_SEC, DEFAULT_FREEZE_DELAY_SEC, min = MIN_DELAY_SEC, max = 3600L)

        if (isAppFrozen(pkg)) {
            if (!autoUnfreeze) return
            setPackageFrozen(pkg, freeze = false)
            recentUnfreezeTime[pkg] = now
            if (autoRefreeze) {
                scheduleRefreeze(pkg, freezeDelaySec * 1000L)
            }
        } else if (autoRefreeze) {
            // 无论是由冰箱页先 pm enable 后启动，还是应用处于临时解冻状态，都重新启动/刷新自动回冻计时
            recentUnfreezeTime[pkg] = now
            scheduleRefreeze(pkg, freezeDelaySec * 1000L)
        }
    }

    private fun scheduleRefreeze(pkg: String, delayMs: Long) {
        val handler = getWorkerHandler()
        cancelPending(pkg, handler)

        val checkAction = {
            pendingTasks.remove(pkg)
            pendingAlarms.remove(pkg)
            val liveCfg = XposedConfigReader.readSnapshot(forceRefresh = true)
            if (liveCfg.isHookEnabled(HOOK_ID, defaultEnabled) && pkg in liveCfg.iceboxPackages) {
                val retrySec = liveCfg.getLong(KEY_FOREGROUND_RETRY_SEC, DEFAULT_FOREGROUND_RETRY_SEC, min = MIN_DELAY_SEC, max = 1800L)
                if (isAppInForeground(pkg)) {
                    scheduleRefreeze(pkg, retrySec * 1000L)
                } else {
                    setPackageFrozen(pkg, freeze = true)
                }
            }
        }

        val app = AndroidAppHelper.currentApplication()
        val am = app?.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        if (am != null) {
            try {
                val listener = AlarmManager.OnAlarmListener { checkAction() }
                pendingAlarms[pkg] = listener
                val triggerAt = SystemClock.elapsedRealtime() + delayMs
                val token = Binder.clearCallingIdentity()
                try {
                    am.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        "RootToolkitIceBox:$pkg",
                        listener,
                        handler
                    )
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
                return
            } catch (t: Throwable) {
                pendingAlarms.remove(pkg)
                XposedBridge.log("$LOG_PREFIX AlarmManager 调度失败，回退 Handler -> ${t.message}")
            }
        }

        val task = Runnable { checkAction() }
        pendingTasks[pkg] = task
        handler.postDelayed(task, delayMs)
    }

    private fun cancelPending(pkg: String, handler: Handler) {
        pendingTasks.remove(pkg)?.let { handler.removeCallbacks(it) }
        pendingAlarms.remove(pkg)?.let { listener ->
            try {
                val am = AndroidAppHelper.currentApplication()?.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                val token = Binder.clearCallingIdentity()
                try {
                    am?.cancel(listener)
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun isAppFrozen(pkg: String): Boolean = try {
        val pm = AndroidAppHelper.currentApplication()?.packageManager ?: return false
        val state = pm.getApplicationEnabledSetting(pkg)
        state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
    } catch (_: Throwable) {
        false
    }

    private fun setPackageFrozen(pkg: String, freeze: Boolean) {
        val newState = if (freeze) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        val token = Binder.clearCallingIdentity()
        try {
            val pm = AndroidAppHelper.currentApplication()?.packageManager
            if (pm != null) {
                pm.setApplicationEnabledSetting(pkg, newState, 0)
                return
            }
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX PM 切换失败 -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        runShell(if (freeze) "pm disable $pkg" else "pm enable $pkg")
    }

    private fun isAppInForeground(pkg: String): Boolean {
        // 熄屏状态视为非前台，直接允许回冻
        val pm = AndroidAppHelper.currentApplication()?.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return false
        val out = runShell("dumpsys activity activities | grep -E -m1 'topResumedActivity=|mResumedActivity[:=]'")
        return out.contains("$pkg/")
    }

    private fun runShell(cmd: String): String = try {
        val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val result = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { it.readText() }
        process.waitFor()
        result
    } catch (t: Throwable) {
        XposedBridge.log("$LOG_PREFIX exec 异常 ($cmd) -> ${t.message}")
        ""
    }

    companion object {
        const val HOOK_ID = "icebox_auto_unfreeze"
        const val KEY_AUTO_UNFREEZE_ENABLED = "hook.$HOOK_ID.auto_unfreeze_enabled"
        const val KEY_FREEZE_DELAY_SEC = "hook.$HOOK_ID.freeze_delay_sec"
        const val KEY_FOREGROUND_RETRY_SEC = "hook.$HOOK_ID.foreground_retry_sec"
        const val KEY_DEBOUNCE_MS = "hook.$HOOK_ID.debounce_ms"

        const val MIN_DELAY_SEC = 5L
        const val DEFAULT_FREEZE_DELAY_SEC = 120L
        const val DEFAULT_FOREGROUND_RETRY_SEC = 60L
        const val DEFAULT_DEBOUNCE_MS = 3000L
        const val DEFAULT_AUTO_UNFREEZE_ENABLED = true

        private const val LOG_PREFIX = "RootToolkit-IceBox:"

        private val pendingTasks = ConcurrentHashMap<String, Runnable>()
        private val pendingAlarms = ConcurrentHashMap<String, AlarmManager.OnAlarmListener>()
        private val recentUnfreezeTime = ConcurrentHashMap<String, Long>()

        @Volatile
        private var workerHandler: Handler? = null

        private fun getWorkerHandler(): Handler {
            workerHandler?.let { return it }
            synchronized(this) {
                workerHandler?.let { return it }
                val thread = HandlerThread("RootToolkitIceBoxWorker").apply { start() }
                return Handler(thread.looper).also { workerHandler = it }
            }
        }
    }
}
