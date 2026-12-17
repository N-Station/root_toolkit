package com.N.toolkit.xposed.hooks

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserHandle
import com.N.toolkit.features.icebox.IceBoxStateSync
import com.N.toolkit.xposed.XposedConfigReader
import com.N.toolkit.xposed.XposedConfigSnapshot
import com.N.toolkit.xposed.XposedSystemContext
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.Field
import java.util.concurrent.ConcurrentHashMap

/**
 * 冰箱自动解冻/回冻 Hook。
 * 拦截 Activity 启动：显式 Intent 或 VIEW/SEND 隐式 Intent 命中托管应用时临时解冻，
 * 使用 AlarmManager ELAPSED_REALTIME_WAKEUP 在超时后检查并回冻。
 */
class IceBoxAutoUnfreezeHook {

    fun onLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val activityStarterClass = XposedHelpers.findClass(
            "com.android.server.wm.ActivityStarter",
            lpparam.classLoader
        )
        XposedBridge.hookAllMethods(
            activityStarterClass,
            "execute",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val token = Binder.clearCallingIdentity()
                    try {
                        val cfg = XposedConfigReader.readSnapshot()
                        val autoUnfreeze = cfg.getBoolean(KEY_AUTO_UNFREEZE_ENABLED, DEFAULT_AUTO_UNFREEZE_ENABLED)
                        val autoRefreeze = cfg.isHookEnabled(HOOK_ID, true)
                        if (!autoUnfreeze && !autoRefreeze) return
                        val managed = cfg.iceboxPackages
                        if (managed.isEmpty()) return

                        val targetPkg = resolveTargetPackage(param, managed) ?: return
                        if (targetPkg !in managed) return
                        handleTargetLaunch(targetPkg, cfg, autoUnfreeze, autoRefreeze)
                    } finally {
                        Binder.restoreCallingIdentity(token)
                    }
                }
            }
        )
        XposedBridge.log("$LOG_PREFIX 已挂载 ActivityStarter 拦截器")
    }

    private fun resolveTargetPackage(
        param: XC_MethodHook.MethodHookParam,
        managed: Set<String>
    ): String? {
        val starter = param.thisObject ?: return null
        val request = getRequest(starter) ?: return null
        val intent = getIntent(request)

        val explicit = getActivityInfoPackage(request)
            ?: intent?.component?.packageName
            ?: intent?.`package`
        if (!explicit.isNullOrEmpty()) return explicit
        if (intent == null) return null

        // 仅解析打开链接与分享两类隐式 Intent
        when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> Unit
            else -> return null
        }

        val pm = currentContext()?.packageManager ?: return null
        return try {
            val flags = PackageManager.MATCH_DISABLED_COMPONENTS or
                PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS or
                PackageManager.MATCH_DEFAULT_ONLY
            val resolved = pm.queryIntentActivities(intent, flags)
            for (i in resolved.indices) {
                val pkg = resolved[i].activityInfo.packageName
                if (pkg in managed) return pkg
            }
            null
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
        val am = currentContext()?.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        pendingAlarms.remove(pkg)?.let { old ->
            val token = Binder.clearCallingIdentity()
            try {
                am.cancel(old)
            } catch (_: Throwable) {
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }

        val listener = AlarmManager.OnAlarmListener {
            pendingAlarms.remove(pkg)
            val liveCfg = XposedConfigReader.readSnapshot(forceRefresh = true)
            if (!liveCfg.isHookEnabled(HOOK_ID, true) || pkg !in liveCfg.iceboxPackages) return@OnAlarmListener
            val retrySec = liveCfg.getLong(KEY_FOREGROUND_RETRY_SEC, DEFAULT_FOREGROUND_RETRY_SEC, min = MIN_DELAY_SEC, max = 1800L)
            if (isAppInForeground(pkg)) {
                scheduleRefreeze(pkg, retrySec * 1000L)
            } else {
                setPackageFrozen(pkg, freeze = true)
            }
        }
        pendingAlarms[pkg] = listener

        val triggerAt = SystemClock.elapsedRealtime() + delayMs
        val token = Binder.clearCallingIdentity()
        try {
            am.setExact(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAt,
                "RootToolkitIceBox:$pkg",
                listener,
                getWorkerHandler()
            )
        } catch (t: Throwable) {
            pendingAlarms.remove(pkg)
            XposedBridge.log("$LOG_PREFIX AlarmManager 调度失败 -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun currentContext(): Context? = XposedSystemContext.get()

    private fun getRequest(starter: Any): Any? {
        val cls = starter.javaClass
        if (starterClass != cls) {
            synchronized(this) {
                if (starterClass != cls) {
                    starterRequestField = try {
                        cls.getDeclaredField("mRequest").apply { isAccessible = true }
                    } catch (_: Throwable) {
                        null
                    }
                    starterClass = cls
                }
            }
        }
        return try {
            starterRequestField?.get(starter)
        } catch (_: Throwable) {
            null
        }
    }

    private fun ensureRequestFields(request: Any) {
        val cls = request.javaClass
        if (requestClass == cls) return
        synchronized(this) {
            if (requestClass == cls) return
            intentField = try {
                cls.getDeclaredField("intent").apply { isAccessible = true }
            } catch (_: Throwable) {
                null
            }
            activityInfoField = try {
                cls.getDeclaredField("activityInfo").apply { isAccessible = true }
            } catch (_: Throwable) {
                null
            }
            requestClass = cls
        }
    }

    private fun getIntent(request: Any): Intent? {
        ensureRequestFields(request)
        return try {
            intentField?.get(request) as? Intent
        } catch (_: Throwable) {
            null
        }
    }

    private fun getActivityInfoPackage(request: Any): String? {
        ensureRequestFields(request)
        return try {
            (activityInfoField?.get(request) as? ActivityInfo)?.packageName?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }

    private fun isDisabledState(state: Int): Boolean =
        state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED

    private fun isAppFrozen(pkg: String): Boolean = try {
        val pm = currentContext()?.packageManager ?: return false
        isDisabledState(pm.getApplicationEnabledSetting(pkg))
    } catch (_: Throwable) {
        false
    }

    private fun setPackageFrozen(pkg: String, freeze: Boolean) {
        val pm = currentContext()?.packageManager ?: return
        val newState = if (freeze) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        val flags = if (freeze) 0 else PackageManager.DONT_KILL_APP
        val token = Binder.clearCallingIdentity()
        try {
            pm.setApplicationEnabledSetting(pkg, newState, flags)
            XposedBridge.log("$LOG_PREFIX 状态切换成功 pkg=$pkg frozen=$freeze")
            notifyUiState(pkg, enabled = !freeze)
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX PM 切换失败 -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    /** 冻结/解冻动作完成后主动推送给 UI，避免 UI 轮询或回查 PackageManager。 */
    @SuppressLint("MissingPermission")
    private fun notifyUiState(pkg: String, enabled: Boolean) {
        try {
            val ctx = currentContext() ?: return
            ctx.sendBroadcastAsUser(
                Intent(IceBoxStateSync.ACTION_PACKAGE_STATE_CHANGED)
                    .setPackage(SELF_PACKAGE)
                    .putExtra(IceBoxStateSync.EXTRA_PACKAGE, pkg)
                    .putExtra(IceBoxStateSync.EXTRA_ENABLED, enabled),
                UserHandle.getUserHandleForUid(0)
            )
            XposedBridge.log("$LOG_PREFIX 已同步 UI 状态 pkg=$pkg enabled=$enabled")
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 同步 UI 状态失败 -> ${t.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun isAppInForeground(pkg: String): Boolean {
        // 熄屏状态视为非前台，直接允许回冻
        val ctx = currentContext() ?: return false
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isInteractive) return false
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false

        val taskToken = Binder.clearCallingIdentity()
        try {
            val topPkg = am.getRunningTasks(3).firstOrNull()?.topActivity?.packageName
            if (!topPkg.isNullOrBlank()) return topPkg == pkg
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 顶层任务检测失败 -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(taskToken)
        }

        val procToken = Binder.clearCallingIdentity()
        try {
            val proc = am.runningAppProcesses?.firstOrNull {
                it.processName == pkg || it.processName.startsWith("$pkg:")
            }
            if (proc != null) {
                return proc.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            }
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 进程重要度检测失败 -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(procToken)
        }
        return false
    }

    companion object {
        const val HOOK_ID = "icebox_auto_unfreeze"
        const val KEY_AUTO_UNFREEZE_ENABLED = "hook.$HOOK_ID.auto_unfreeze_enabled"
        const val KEY_FREEZE_DELAY_SEC = "hook.$HOOK_ID.freeze_delay_sec"
        const val KEY_FOREGROUND_RETRY_SEC = "hook.$HOOK_ID.foreground_retry_sec"
        const val KEY_DEBOUNCE_MS = "hook.$HOOK_ID.debounce_ms"

        const val SELF_PACKAGE = "com.N.toolkit"
        const val MIN_DELAY_SEC = 5L
        const val DEFAULT_FREEZE_DELAY_SEC = 120L
        const val DEFAULT_FOREGROUND_RETRY_SEC = 60L
        const val DEFAULT_DEBOUNCE_MS = 3000L
        const val DEFAULT_AUTO_UNFREEZE_ENABLED = true

        private const val LOG_PREFIX = "RootToolkit-IceBox:"

        private val pendingAlarms = ConcurrentHashMap<String, AlarmManager.OnAlarmListener>()
        private val recentUnfreezeTime = ConcurrentHashMap<String, Long>()

        @Volatile
        private var workerHandler: Handler? = null

        @Volatile
        private var starterClass: Class<*>? = null
        @Volatile
        private var starterRequestField: Field? = null
        @Volatile
        private var requestClass: Class<*>? = null
        @Volatile
        private var intentField: Field? = null
        @Volatile
        private var activityInfoField: Field? = null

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
