package com.N.toolkit.xposed.hooks

import android.app.AndroidAppHelper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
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
 */
class IceBoxAutoUnfreezeHook : XposedHookModule {

    override val id: String = HOOK_ID
    override val displayName: String = "冰箱自动解冻回冻"
    override val description: String = "拦截被冻结应用的启动调用，临时解冻并在退后台后自动回冻"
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

                        handleTargetLaunch(targetPkg, liveCfg)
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

    private fun handleTargetLaunch(pkg: String, cfg: XposedConfigSnapshot) {
        val now = System.currentTimeMillis()
        val debounceMs = cfg.getLong(KEY_DEBOUNCE_MS, DEFAULT_DEBOUNCE_MS, min = 500L, max = 60_000L)
        val lastTime = recentUnfreezeTime[pkg] ?: 0L
        if (now - lastTime < debounceMs) return

        val freezeDelaySec = cfg.getLong(KEY_FREEZE_DELAY_SEC, DEFAULT_FREEZE_DELAY_SEC, min = 10L, max = 3600L)

        val autoUnfreeze = cfg.getBoolean(KEY_AUTO_UNFREEZE_ENABLED, DEFAULT_AUTO_UNFREEZE_ENABLED)
        val autoRefreeze = cfg.isHookEnabled(HOOK_ID, defaultEnabled)
        if (isAppFrozen(pkg)) {
            if (!autoUnfreeze) return
            setPackageFrozen(pkg, freeze = false)
            recentUnfreezeTime[pkg] = now
            if (autoRefreeze) scheduleRefreeze(pkg, freezeDelaySec * 1000L)
        } else if (pendingTasks.containsKey(pkg) && autoRefreeze) {
            recentUnfreezeTime[pkg] = now
            scheduleRefreeze(pkg, freezeDelaySec * 1000L)
        }
    }

    private fun scheduleRefreeze(pkg: String, delayMs: Long) {
        val handler = getWorkerHandler()
        pendingTasks.remove(pkg)?.let { handler.removeCallbacks(it) }
        val task = Runnable {
            pendingTasks.remove(pkg)
            val liveCfg = XposedConfigReader.readSnapshot(forceRefresh = true)
            if (!liveCfg.isHookEnabled(HOOK_ID, defaultEnabled)) return@Runnable
            if (pkg !in liveCfg.iceboxPackages) return@Runnable

            val retrySec = liveCfg.getLong(KEY_FOREGROUND_RETRY_SEC, DEFAULT_FOREGROUND_RETRY_SEC, min = 10L, max = 1800L)

            if (isAppInForeground(pkg)) {
                scheduleRefreeze(pkg, retrySec * 1000L)
            } else {
                setPackageFrozen(pkg, freeze = true)
            }
        }
        pendingTasks[pkg] = task
        handler.postDelayed(task, delayMs)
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

        const val DEFAULT_FREEZE_DELAY_SEC = 120L
        const val DEFAULT_FOREGROUND_RETRY_SEC = 60L
        const val DEFAULT_DEBOUNCE_MS = 3000L
        const val DEFAULT_AUTO_UNFREEZE_ENABLED = true

        private const val LOG_PREFIX = "RootToolkit-IceBox:"

        private val pendingTasks = ConcurrentHashMap<String, Runnable>()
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
