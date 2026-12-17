package com.N.toolbox.xposed.hooks

import android.app.AndroidAppHelper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import com.N.toolbox.xposed.XposedConfigReader
import com.N.toolbox.xposed.XposedConfigSnapshot
import com.N.toolbox.xposed.XposedHookModule
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap

/**
 * 极简冰箱自动解冻/回冻 Hook（由 IceBox-Helper 整合重构）。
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
                        if (!liveCfg.isHookEnabled(HOOK_ID, defaultEnabled)) return

                        val targetPkg = extractTargetPackage(param) ?: return
                        if (targetPkg !in getManagedPackages()) return

                        handleTargetLaunch(targetPkg, liveCfg)
                    }
                }
            )
            XposedBridge.log("$LOG_PREFIX 已成功挂载 ActivityStarter 拦截器")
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
            val reqField = instance.javaClass.getDeclaredField("mRequest").apply {
                isAccessible = true
            }
            val req = reqField.get(instance) ?: return null
            val intentField = req.javaClass.getDeclaredField("intent").apply {
                isAccessible = true
            }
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
        if (now - lastTime < debounceMs) {
            return
        }

        val freezeDelaySec = cfg.getLong(KEY_FREEZE_DELAY_SEC, DEFAULT_FREEZE_DELAY_SEC, min = 10L, max = 3600L)
        val verbose = cfg.getBoolean(KEY_VERBOSE_LOG, true)

        if (isAppFrozen(pkg)) {
            setPackageFrozen(pkg, freeze = false)
            recentUnfreezeTime[pkg] = now
            if (verbose) {
                XposedBridge.log("$LOG_PREFIX 检测到调用，已自动解冻 $pkg (${freezeDelaySec}秒后回冻)")
            }
            scheduleRefreeze(pkg, freezeDelaySec * 1000L)
        } else if (pendingTasks.containsKey(pkg)) {
            recentUnfreezeTime[pkg] = now
            scheduleRefreeze(pkg, freezeDelaySec * 1000L)
        }
    }

    private fun scheduleRefreeze(pkg: String, delayMs: Long) {
        pendingTasks.remove(pkg)?.let { oldTask ->
            workerHandler.removeCallbacks(oldTask)
        }
        val task = Runnable {
            pendingTasks.remove(pkg)
            val liveCfg = XposedConfigReader.readSnapshot()
            if (!liveCfg.isHookEnabled(HOOK_ID, defaultEnabled)) return@Runnable
            if (pkg !in getManagedPackages()) return@Runnable

            val retrySec = liveCfg.getLong(
                KEY_FOREGROUND_RETRY_SEC,
                DEFAULT_FOREGROUND_RETRY_SEC,
                min = 10L,
                max = 1800L
            )
            val verbose = liveCfg.getBoolean(KEY_VERBOSE_LOG, true)

            if (isAppInForeground(pkg)) {
                if (verbose) {
                    XposedBridge.log("$LOG_PREFIX $pkg 仍在屏幕前台，顺延 ${retrySec} 秒后再检测回冻")
                }
                scheduleRefreeze(pkg, retrySec * 1000L)
            } else {
                setPackageFrozen(pkg, freeze = true)
                if (verbose) {
                    XposedBridge.log("$LOG_PREFIX 已自动回冻 $pkg")
                }
            }
        }
        pendingTasks[pkg] = task
        workerHandler.postDelayed(task, delayMs)
    }

    private fun getManagedPackages(): Set<String> {
        return try {
            val file = File(LIST_CONFIG_PATH)
            if (!file.exists()) {
                cachedPackages = emptySet()
                lastModified = -1L
                return emptySet()
            }
            val mod = file.lastModified()
            if (mod != lastModified) {
                cachedPackages = file.readLines(Charsets.UTF_8)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .toSet()
                lastModified = mod
            }
            cachedPackages
        } catch (_: Throwable) {
            cachedPackages
        }
    }

    private fun isAppFrozen(pkg: String): Boolean {
        return try {
            val pm = AndroidAppHelper.currentApplication()?.packageManager ?: return false
            val state = pm.getApplicationEnabledSetting(pkg)
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
        } catch (_: Throwable) {
            false
        }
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
            XposedBridge.log("$LOG_PREFIX 系统接口切换状态失败，回退 Shell -> ${t.message}")
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        val cmd = if (freeze) "pm disable $pkg" else "pm enable $pkg"
        runShell(cmd)
    }

    private fun isAppInForeground(pkg: String): Boolean {
        val out = runShell("dumpsys window|grep ntF")
        if (out.contains("mCurrentFocus=Window{") && out.contains("$pkg/")) {
            return true
        }
        val actOut = runShell("dumpsys activity activities | grep -E 'topResumedActivity=|mResumedActivity[:=]' | head -n 1")
        return actOut.contains("$pkg/")
    }

    private fun runShell(cmd: String): String {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
            val result = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }
            process.waitFor()
            result
        } catch (t: Throwable) {
            XposedBridge.log("$LOG_PREFIX 命令执行异常 ($cmd) -> ${t.message}")
            ""
        }
    }

    companion object {
        const val HOOK_ID = "icebox_auto_unfreeze"
        const val LIST_CONFIG_PATH = "/data/system/icebox_list.conf"
        const val KEY_FREEZE_DELAY_SEC = "hook.$HOOK_ID.freeze_delay_sec"
        const val KEY_FOREGROUND_RETRY_SEC = "hook.$HOOK_ID.foreground_retry_sec"
        const val KEY_DEBOUNCE_MS = "hook.$HOOK_ID.debounce_ms"
        const val KEY_VERBOSE_LOG = "hook.$HOOK_ID.verbose_log"

        const val DEFAULT_FREEZE_DELAY_SEC = 120L
        const val DEFAULT_FOREGROUND_RETRY_SEC = 60L
        const val DEFAULT_DEBOUNCE_MS = 5000L

        private const val LOG_PREFIX = "IceBox-Helper:"

        @Volatile
        private var lastModified: Long = -1L

        @Volatile
        private var cachedPackages: Set<String> = emptySet()

        private val pendingTasks = ConcurrentHashMap<String, Runnable>()
        private val recentUnfreezeTime = ConcurrentHashMap<String, Long>()

        private val workerThread = HandlerThread("RootToolkitIceBoxWorker").apply { start() }
        private val workerHandler = Handler(workerThread.looper)
    }
}
