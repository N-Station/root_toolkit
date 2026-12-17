package com.N.toolkit.features.icebox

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
import com.N.toolkit.core.ShellResult
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.features.appmanager.AppInfoItem
import com.N.toolkit.features.appmanager.AppManagerHelper
import com.N.toolkit.xposed.hooks.IceBoxAutoUnfreezeHook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object IceBoxHelper {
    private const val PREFS_NAME = "icebox_prefs"
    private const val KEY_MANAGED_PACKAGES = "managed_packages"
    private const val KEY_AUTO_SHORTCUTS = "auto_create_shortcuts"

    const val ACTION_LAUNCH_SHORTCUT = "com.N.toolkit.icebox.ACTION_LAUNCH_SHORTCUT"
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
     * 读取受管列表（应用私有配置，通过 IPC 实时提供给 Xposed Hook）。
     */
    suspend fun loadManagedPackages(context: Context): Set<String> = withContext(Dispatchers.IO) {
        getManagedPackagesLocal(context)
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
        val sorted = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        saveLocalManagedPackages(context, sorted)
        true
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

}
