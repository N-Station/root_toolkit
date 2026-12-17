package com.N.toolkit.features.icebox

import android.content.Context
import android.content.Intent
import com.N.toolkit.core.ShellResult
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.features.appmanager.AppInfoItem
import com.N.toolkit.features.appmanager.AppManagerHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object IceBoxHelper {
    private const val PREFS_NAME = "icebox_prefs"
    private const val KEY_MANAGED_PACKAGES = "managed_packages"

    fun getManagedPackagesLocal(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_MANAGED_PACKAGES, emptySet())?.toSet() ?: emptySet()

    suspend fun loadManagedApps(context: Context): List<AppInfoItem> = withContext(Dispatchers.IO) {
        val managed = getManagedPackagesLocal(context)
        if (managed.isEmpty()) return@withContext emptyList()
        val byPkg = AppManagerHelper.loadApps(context).associateBy { it.packageName }
        managed.mapNotNull { byPkg[it] }
            .sortedWith(compareByDescending<AppInfoItem> { it.isEnabled }.thenBy { it.appName.lowercase() })
    }

    suspend fun addManagedPackage(context: Context, packageName: String): Boolean = withContext(Dispatchers.IO) {
        val updated = getManagedPackagesLocal(context).toMutableSet().apply { add(packageName) }
        saveLocalManagedPackages(context, updated)
        true
    }

    suspend fun removeManagedPackage(context: Context, packageName: String): Boolean = withContext(Dispatchers.IO) {
        val updated = getManagedPackagesLocal(context).toMutableSet().apply { remove(packageName) }
        saveLocalManagedPackages(context, updated)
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
        if (!res.success) ToolboxKit.logFeatureError("冰箱", "冻结 $packageName 失败: ${res.output}")
        return res
    }

    suspend fun unfreezeApp(packageName: String): ShellResult {
        val res = ToolboxKit.execShell("pm enable --user 0 $packageName || pm enable $packageName")
        if (!res.success) ToolboxKit.logFeatureError("冰箱", "解冻 $packageName 失败: ${res.output}")
        return res
    }

    suspend fun freezeAllRunning(apps: List<AppInfoItem>): Int = withContext(Dispatchers.IO) {
        var count = 0
        for (app in apps) {
            if (app.isEnabled && freezeApp(app.packageName).success) count++
        }
        count
    }

    suspend fun unfreezeAndLaunch(context: Context, packageName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val enableRes = unfreezeApp(packageName)
            if (!enableRes.success) {
                throw IllegalStateException("解冻失败，请检查 Root 权限")
            }
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                withContext(Dispatchers.Main) {
                    context.startActivity(launchIntent)
                }
            } else {
                val monkeyRes = ToolboxKit.execShell("monkey -p $packageName -c android.intent.category.LAUNCHER 1", log = false)
                if (!monkeyRes.success) throw IllegalStateException("未找到启动入口")
            }
        }
    }
}
