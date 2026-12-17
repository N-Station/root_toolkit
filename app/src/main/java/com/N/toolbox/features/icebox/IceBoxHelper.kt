package com.N.toolbox.features.icebox

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ShellResult
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.features.appmanager.AppInfoItem
import com.N.toolbox.features.appmanager.AppManagerHelper
import com.N.toolbox.xposed.XposedConfigReader
import com.N.toolbox.xposed.XposedStatus
import com.N.toolbox.xposed.hooks.IceBoxAutoUnfreezeHook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object IceBoxHelper {
    private const val PREFS_NAME = "icebox_prefs"
    private const val KEY_MANAGED_PACKAGES = "managed_packages"
    private const val KEY_AUTO_SHORTCUTS = "auto_create_shortcuts"

    const val ACTION_LAUNCH_SHORTCUT = "com.N.toolbox.icebox.ACTION_LAUNCH_SHORTCUT"
    const val EXTRA_PACKAGE_NAME = "extra_package_name"

    fun getManagedPackagesLocal(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_MANAGED_PACKAGES, emptySet())?.toSet() ?: emptySet()
    }

    fun isAutoShortcutsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SHORTCUTS, false)

    fun setAutoShortcutsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_SHORTCUTS, enabled)
            .commit()
    }

    /**
     * 读取受管列表：若本地为空则自动尝试从 /data/system/icebox_list.conf 迁移既有列表。
     */
    suspend fun loadManagedPackages(context: Context): Set<String> = withContext(Dispatchers.IO) {
        val local = getManagedPackagesLocal(context)
        if (local.isNotEmpty()) return@withContext local

        val res = ToolboxKit.execShell("cat ${IceBoxAutoUnfreezeHook.LIST_CONFIG_PATH} 2>/dev/null", log = false)
        if (res.success && res.output.isNotBlank()) {
            val imported = res.output.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toSet()
            if (imported.isNotEmpty()) {
                saveLocalManagedPackages(context, imported)
                return@withContext imported
            }
        }
        emptySet()
    }

    /**
     * 加载冰箱受管应用详情，运行中（已解冻）应用置顶排序。
     */
    suspend fun loadManagedApps(context: Context): List<AppInfoItem> = withContext(Dispatchers.IO) {
        val managed = loadManagedPackages(context)
        if (managed.isEmpty()) return@withContext emptyList()
        val allApps = AppManagerHelper.loadApps(context)
        val byPkg = allApps.associateBy { it.packageName }
        managed.mapNotNull { pkg -> byPkg[pkg] }
            .sortedWith(compareByDescending<AppInfoItem> { it.isEnabled }.thenBy { it.appName.lowercase() })
    }

    suspend fun addManagedPackage(context: Context, packageName: String): Boolean = withContext(Dispatchers.IO) {
        val updated = loadManagedPackages(context).toMutableSet()
        updated.add(packageName)
        saveAndSyncManagedPackages(context, updated)
    }

    suspend fun removeManagedPackage(context: Context, packageName: String): Boolean = withContext(Dispatchers.IO) {
        val updated = loadManagedPackages(context).toMutableSet()
        updated.remove(packageName)
        saveAndSyncManagedPackages(context, updated)
    }

    suspend fun saveAndSyncManagedPackages(context: Context, packages: Set<String>): Boolean = withContext(Dispatchers.IO) {
        val sorted = packages.map { it.trim() }.filter { it.isNotEmpty() }.sorted()
        saveLocalManagedPackages(context, sorted.toSet())
        val path = IceBoxAutoUnfreezeHook.LIST_CONFIG_PATH
        val cmd = if (sorted.isEmpty()) {
            ": > $path && chmod 644 $path"
        } else {
            val body = sorted.joinToString("\n")
            "cat << 'CONF_EOF' > $path\n$body\nCONF_EOF\nchmod 644 $path"
        }
        val res = ToolboxKit.execShell(cmd, log = false)
        if (!res.success) {
            ToolboxKit.logFeatureError("极简冰箱", "同步受管列表失败: ${res.output}")
        }
        res.success
    }

    private fun saveLocalManagedPackages(context: Context, packages: Set<String>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_MANAGED_PACKAGES, packages.toSet())
            .commit()
    }

    suspend fun freezeApp(packageName: String): ShellResult {
        val res = ToolboxKit.execShell("pm disable $packageName")
        if (!res.success) {
            ToolboxKit.logFeatureError("极简冰箱", "冻结 $packageName 失败: ${res.output}")
        }
        return res
    }

    suspend fun unfreezeApp(packageName: String): ShellResult {
        val res = ToolboxKit.execShell("pm enable $packageName")
        if (!res.success) {
            ToolboxKit.logFeatureError("极简冰箱", "解冻 $packageName 失败: ${res.output}")
        }
        return res
    }

    suspend fun freezeAllRunning(apps: List<AppInfoItem>): Int = withContext(Dispatchers.IO) {
        val targets = apps.filter { it.isEnabled }
        if (targets.isEmpty()) return@withContext 0
        var frozenCount = 0
        for (app in targets) {
            if (freezeApp(app.packageName).success) {
                frozenCount++
            }
        }
        frozenCount
    }

    fun isPackageFrozen(context: Context, packageName: String): Boolean {
        return try {
            val state = context.packageManager.getApplicationEnabledSetting(packageName)
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 解冻（如已冻结）并启动目标应用。
     */
    suspend fun unfreezeAndLaunch(context: Context, packageName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (isPackageFrozen(context, packageName)) {
                val enableRes = unfreezeApp(packageName)
                if (!enableRes.success) {
                    throw IllegalStateException("解冻失败，请检查 Root 权限")
                }
            }
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                withContext(Dispatchers.Main) {
                    context.startActivity(launchIntent)
                }
            } else {
                val monkeyRes = ToolboxKit.execShell(
                    "monkey -p $packageName -c android.intent.category.LAUNCHER 1",
                    log = false
                )
                if (!monkeyRes.success) {
                    throw IllegalStateException("该应用无启动入口")
                }
            }
        }
    }

    /**
     * 创建保留桌面图标的快捷方式（AdaptiveBitmap 适配 Pixel/EvoX 等桌面拖拽）。
     */
    fun pinAppShortcut(context: Context, app: AppInfoItem): Result<Boolean> {
        return runCatching {
            if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
                throw IllegalStateException("当前桌面不支持创建快捷方式")
            }
            val intent = Intent(context, IceBoxShortcutActivity::class.java).apply {
                action = ACTION_LAUNCH_SHORTCUT
                putExtra(EXTRA_PACKAGE_NAME, app.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val icon = loadAdaptiveIcon(context, app)
            val shortcut = ShortcutInfoCompat.Builder(context, "icebox_pin_${app.packageName}")
                .setShortLabel(app.appName.ifBlank { app.packageName })
                .setLongLabel(app.appName.ifBlank { app.packageName })
                .setIcon(icon)
                .setIntent(intent)
                .build()
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        }
    }

    private fun loadAdaptiveIcon(context: Context, app: AppInfoItem): IconCompat {
        val drawable = loadIconDrawable(context, app)
        if (drawable == null) {
            return IconCompat.createWithResource(context, android.R.drawable.sym_def_app_icon)
        }
        val sizePx = 192
        val insetPx = 32
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(insetPx, insetPx, sizePx - insetPx, sizePx - insetPx)
        drawable.draw(canvas)
        return IconCompat.createWithAdaptiveBitmap(bitmap)
    }

    fun loadIconDrawable(context: Context, app: AppInfoItem): Drawable? {
        val pm = context.packageManager
        try {
            return pm.getApplicationIcon(app.packageName)
        } catch (_: Exception) {
        }
        try {
            val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(app.packageName, PackageManager.ApplicationInfoFlags.of(flags.toLong())).loadIcon(pm)
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(app.packageName, flags).loadIcon(pm)
            }
        } catch (_: Exception) {
        }
        if (app.sourceDir.isNotEmpty()) {
            try {
                @Suppress("DEPRECATION")
                val pkgInfo = pm.getPackageArchiveInfo(app.sourceDir, 0)
                val appInfo = pkgInfo?.applicationInfo
                if (appInfo != null) {
                    appInfo.sourceDir = app.sourceDir
                    appInfo.publicSourceDir = app.sourceDir
                    return appInfo.loadIcon(pm)
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    /**
     * 导出诊断日志到 Download/RootToolkit/logs/icebox_log.txt。
     */
    suspend fun exportDiagnosticLog(context: Context): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val localList = loadManagedPackages(context).sorted()
            val listConf = ToolboxKit.execShell("cat ${IceBoxAutoUnfreezeHook.LIST_CONFIG_PATH} 2>&1", log = false).output
            val xposedConf = ToolboxKit.execShell("cat ${XposedConfigReader.CONFIG_PATH} 2>&1", log = false).output
            val logcat = ToolboxKit.execShell(
                "logcat -d -t 200 | grep -iE 'IceBox|RootToolkit|Xposed|LSPosed' 2>&1",
                log = false
            ).output.ifBlank { "(暂无匹配日志)" }

            val report = buildString {
                appendLine("=== RootToolkit 极简冰箱诊断日志 ===")
                appendLine("导出时间: $timeStr")
                appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
                appendLine("权限模式: ${PrivilegeManager.state.value.mode.label} (${PrivilegeManager.state.value.provider})")
                appendLine("LSPosed 激活: ${XposedStatus.isModuleActive()}")
                appendLine("受管应用数量: ${localList.size}")
                appendLine()
                appendLine("=== 本地受管列表 ===")
                if (localList.isEmpty()) appendLine("(空)") else localList.forEach { appendLine(it) }
                appendLine()
                appendLine("=== ${IceBoxAutoUnfreezeHook.LIST_CONFIG_PATH} ===")
                appendLine(listConf.ifBlank { "(读取失败或为空)" })
                appendLine()
                appendLine("=== ${XposedConfigReader.CONFIG_PATH} ===")
                appendLine(xposedConf.ifBlank { "(使用默认配置)" })
                appendLine()
                appendLine("=== 相关 Logcat (最近 200 行) ===")
                appendLine(logcat)
            }

            val fileName = "icebox_log.txt"
            AppManagerHelper.saveToDownloads(context, "RootToolkit/logs", fileName, "text/plain") { out ->
                out.write(report.toByteArray(Charsets.UTF_8))
            }
            "Download/RootToolkit/logs/$fileName"
        }
    }
}
