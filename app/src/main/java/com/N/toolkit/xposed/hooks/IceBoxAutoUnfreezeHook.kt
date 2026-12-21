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
import java.util.concurrent.atomic.AtomicBoolean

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
                    try {
                        if (XposedConfigReader.needsInitialization()) {
                            XposedConfigReader.ensureInitializedAsync(getWorkerHandler())
                        }
                        val cfg = XposedConfigReader.getCachedSnapshot()
                        val autoUnfreeze = cfg.getBoolean(KEY_AUTO_UNFREEZE_ENABLED, DEFAULT_AUTO_UNFREEZE_ENABLED)
                        val autoRefreeze = cfg.isHookEnabled(HOOK_ID, true)
                        if (!autoUnfreeze && !autoRefreeze) return
                        val managed = cfg.iceboxPackages
                        if (managed.isEmpty()) return

                        val starter = param.thisObject ?: return
                        val targetPkg = resolveTargetPackage(starter, managed) ?: return
                        if (targetPkg !in managed) return
                        handleTargetLaunch(starter, targetPkg, cfg, autoUnfreeze, autoRefreeze)
                    } catch (t: Throwable) {
                        XposedBridge.log("$LOG_PREFIX ActivityStarter 拦截异常 -> ${t.message}")
                    }
                }
            }
        )
        XposedBridge.log("$LOG_PREFIX 已挂载 ActivityStarter 拦截器")
    }

    private fun resolveTargetPackage(
        starter: Any,
        managed: Set<String>
    ): String? {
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

        // 已持有 WindowManagerGlobalLock（或无法确认锁态保守降级）时跳过同步 PackageManager 查询
        if (holdsGlobalLock(starter)) return null

        val pm = currentContext()?.packageManager ?: return null
        val token = Binder.clearCallingIdentity()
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
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun handleTargetLaunch(
        starter: Any,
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

        // 若当前线程已持有 WindowManagerGlobalLock（如 ActivityStartController.startActivities）或保守降级，
        // 严禁执行同步 PackageManager 写操作，仅异步刷新自动回冻计时
        if (holdsGlobalLock(starter)) {
            if (autoRefreeze) {
                recentUnfreezeTime[pkg] = now
                scheduleRefreezeAsync(pkg, freezeDelaySec * 1000L)
            }
            return
        }

        val token = Binder.clearCallingIdentity()
        try {
            if (isAppFrozen(pkg)) {
                if (!autoUnfreeze) return
                setPackageFrozen(pkg, freeze = false)
                recentUnfreezeTime[pkg] = now
                if (autoRefreeze) {
                    scheduleRefreezeAsync(pkg, freezeDelaySec * 1000L)
                }
            } else if (autoRefreeze) {
                // 无论是由冰箱页先 pm enable 后启动，还是应用处于临时解冻状态，都重新启动/刷新自动回冻计时
                recentUnfreezeTime[pkg] = now
                scheduleRefreezeAsync(pkg, freezeDelaySec * 1000L)
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    /** 将 AlarmManager 取消与注册统一投递至独立工作线程，避免在 ActivityStarter 热路径获取跨服务锁。 */
    private fun scheduleRefreezeAsync(pkg: String, delayMs: Long) {
        try {
            getWorkerHandler().post { scheduleRefreezeOnWorker(pkg, delayMs) }
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 投递回冻调度失败 -> ${t.message}")
        }
    }

    private fun scheduleRefreezeOnWorker(pkg: String, delayMs: Long) {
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

        val listener = object : AlarmManager.OnAlarmListener {
            override fun onAlarm() {
                pendingAlarms.remove(pkg, this)
                if (!XposedConfigReader.isInitialized()) {
                    XposedConfigReader.refreshNowOnWorker()
                }
                val liveCfg = XposedConfigReader.getCachedSnapshot()
                if (!liveCfg.isHookEnabled(HOOK_ID, true) || pkg !in liveCfg.iceboxPackages) return
                val retrySec = liveCfg.getLong(KEY_FOREGROUND_RETRY_SEC, DEFAULT_FOREGROUND_RETRY_SEC, min = MIN_DELAY_SEC, max = 1800L)
                if (isAppInForeground(pkg)) {
                    scheduleRefreezeOnWorker(pkg, retrySec * 1000L)
                } else {
                    setPackageFrozen(pkg, freeze = true)
                }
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
            pendingAlarms.remove(pkg, listener)
            XposedBridge.log("$LOG_PREFIX AlarmManager 调度失败 -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun currentContext(): Context? = XposedSystemContext.get()

    /**
     * 判断当前线程是否已持有 WindowManagerGlobalLock。
     * 反射失败或字段缺失时按保守策略返回 true，绝不向 system_server 热路径抛未捕获异常。
     */
    private fun holdsGlobalLock(starter: Any): Boolean {
        return try {
            val sCls = starter.javaClass
            if (starterServiceClass != sCls) {
                synchronized(this) {
                    if (starterServiceClass != sCls) {
                        starterServiceField = findFieldInHierarchy(
                            sCls,
                            "mService",
                            "ActivityTaskManagerService"
                        )
                        starterServiceClass = sCls
                    }
                }
            }
            val service = starterServiceField?.get(starter)
            if (service == null) {
                logGlobalLockFallbackOnce("未获取到 ActivityStarter.mService，按持锁保守降级")
                return true
            }

            val svcCls = service.javaClass
            if (serviceGlobalLockClass != svcCls) {
                synchronized(this) {
                    if (serviceGlobalLockClass != svcCls) {
                        serviceGlobalLockField = findFieldInHierarchy(
                            svcCls,
                            "mGlobalLock",
                            "WindowManagerGlobalLock"
                        )
                        serviceGlobalLockClass = svcCls
                    }
                }
            }
            val lock = serviceGlobalLockField?.get(service)
            if (lock == null) {
                logGlobalLockFallbackOnce("未获取到 ActivityTaskManagerService.mGlobalLock，按持锁保守降级")
                return true
            }
            Thread.holdsLock(lock)
        } catch (t: Throwable) {
            logGlobalLockFallbackOnce("检测 WindowManagerGlobalLock 异常 (${t.message})，按持锁保守降级")
            true
        }
    }

    private fun findFieldInHierarchy(
        startCls: Class<*>,
        fieldName: String,
        fallbackTypeSimpleName: String
    ): Field? {
        var cls: Class<*>? = startCls
        while (cls != null && cls != Any::class.java) {
            try {
                return cls.getDeclaredField(fieldName).apply { isAccessible = true }
            } catch (_: Throwable) {
            }
            cls = cls.superclass
        }
        cls = startCls
        while (cls != null && cls != Any::class.java) {
            try {
                val matched = cls.declaredFields.firstOrNull {
                    it.type.simpleName == fallbackTypeSimpleName
                }
                if (matched != null) {
                    matched.isAccessible = true
                    return matched
                }
            } catch (_: Throwable) {
            }
            cls = cls.superclass
        }
        return null
    }

    private fun logGlobalLockFallbackOnce(msg: String) {
        if (globalLockFallbackLogged.compareAndSet(false, true)) {
            try {
                XposedBridge.log("$LOG_PREFIX $msg")
            } catch (_: Throwable) {
            }
        }
    }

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
            notifyUiStateAsync(pkg, enabled = !freeze)
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX PM 切换失败 -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    /** 异步推送冻结/解冻状态给 UI，避免在 ActivityStarter 线程同步进入 AMS 广播锁。 */
    private fun notifyUiStateAsync(pkg: String, enabled: Boolean) {
        try {
            getWorkerHandler().post { notifyUiStateOnWorker(pkg, enabled) }
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 投递 UI 状态同步失败 -> ${t.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun notifyUiStateOnWorker(pkg: String, enabled: Boolean) {
        val token = Binder.clearCallingIdentity()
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
        } finally {
            Binder.restoreCallingIdentity(token)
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
        private val globalLockFallbackLogged = AtomicBoolean(false)

        @Volatile
        private var workerHandler: Handler? = null

        @Volatile
        private var starterClass: Class<*>? = null
        @Volatile
        private var starterRequestField: Field? = null
        @Volatile
        private var starterServiceClass: Class<*>? = null
        @Volatile
        private var starterServiceField: Field? = null
        @Volatile
        private var serviceGlobalLockClass: Class<*>? = null
        @Volatile
        private var serviceGlobalLockField: Field? = null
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
