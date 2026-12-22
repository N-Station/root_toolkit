package com.N.toolkit.features.icebox

import android.content.Context
import android.content.pm.PackageManager
import com.N.toolkit.core.AppIconLoader
import com.N.toolkit.core.ShellResult
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.features.appmanager.AppInfoItem
import com.N.toolkit.features.appmanager.AppManagerHelper
import com.N.toolkit.xposed.XposedConfigProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object IceBoxHelper {
    private const val PREFS_NAME = "icebox_prefs"
    private const val KEY_MANAGED_PACKAGES = "managed_packages"

    @Volatile
    var cachedApps: List<AppInfoItem> = emptyList()
        private set

    fun getManagedPackagesLocal(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_MANAGED_PACKAGES, emptySet())?.toSet() ?: emptySet()

    suspend fun loadManagedApps(context: Context, forceRefresh: Boolean = false): List<AppInfoItem> = withContext(Dispatchers.IO) {
        if (!forceRefresh && cachedApps.isNotEmpty()) return@withContext cachedApps
        val managed = getManagedPackagesLocal(context)
        if (managed.isEmpty()) {
            cachedApps = emptyList()
            return@withContext emptyList()
        }
        val byPkg = AppManagerHelper.loadApps(context, forceRefresh = forceRefresh).associateBy { it.packageName }
        val apps = managed.mapNotNull { byPkg[it] }
            .sortedWith(compareByDescending<AppInfoItem> { it.isEnabled }.thenBy { it.appName.lowercase() })
        AppIconLoader.preload(context, apps)
        cachedApps = apps
        apps
    }

    /**
     * 接收 Hook 主动推送的冻结/解冻状态并直接更新本地缓存，不重新查询 PackageManager。
     */
    /** 轻量校准已缓存冰箱应用的启用/冻结状态（仅在页面恢复时兜底外部变更或漏收广播）。 */
    suspend fun refreshFrozenStates(context: Context): List<AppInfoItem> = withContext(Dispatchers.IO) {
        val current = cachedApps
        if (current.isEmpty()) return@withContext current
        val pm = context.applicationContext.packageManager
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        val updated = current.map { item ->
            val enabled = try {
                val state = pm.getApplicationEnabledSetting(item.packageName)
                val infoEnabled = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(item.packageName, PackageManager.ApplicationInfoFlags.of(flags.toLong())).enabled
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(item.packageName, flags).enabled
                }
                infoEnabled &&
                    state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
                    state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER &&
                    state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
            } catch (_: Exception) {
                item.isEnabled
            }
            if (enabled == item.isEnabled) item else item.copy(isEnabled = enabled)
        }.sortedWith(compareByDescending<AppInfoItem> { it.isEnabled }.thenBy { it.appName.lowercase() })
        cachedApps = updated
        updated
    }

    fun applyPushedEnabledState(packageName: String, enabled: Boolean): List<AppInfoItem> {
        updateCachedEnabledState(packageName, enabled)
        return cachedApps
    }

    suspend fun addManagedPackage(context: Context, item: AppInfoItem): Boolean = withContext(Dispatchers.IO) {
        val updated = getManagedPackagesLocal(context).toMutableSet().apply { add(item.packageName) }
        saveLocalManagedPackages(context, updated)
        AppIconLoader.load(context, item.packageName, item.sourceDir)
        if (cachedApps.none { it.packageName == item.packageName }) {
            cachedApps = (cachedApps + item)
                .sortedWith(compareByDescending<AppInfoItem> { it.isEnabled }.thenBy { it.appName.lowercase() })
        }
        true
    }

    suspend fun removeManagedPackage(context: Context, packageName: String): Boolean = withContext(Dispatchers.IO) {
        val updated = getManagedPackagesLocal(context).toMutableSet().apply { remove(packageName) }
        saveLocalManagedPackages(context, updated)
        cachedApps = cachedApps.filterNot { it.packageName == packageName }
        true
    }

    private fun updateCachedEnabledState(packageName: String, enabled: Boolean) {
        if (cachedApps.isEmpty()) return
        val updated = cachedApps.map {
            if (it.packageName == packageName) it.copy(isEnabled = enabled) else it
        }
        if (updated == cachedApps) return
        cachedApps = updated.sortedWith(
            compareByDescending<AppInfoItem> { it.isEnabled }.thenBy { it.appName.lowercase() }
        )
    }

    private fun saveLocalManagedPackages(context: Context, packages: Set<String>) {
        val ok = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_MANAGED_PACKAGES, packages.toSet())
            .commit()
        if (ok) {
            XposedConfigProvider.notifyChanged(context)
        }
    }

    suspend fun freezeApp(packageName: String): ShellResult {
        val res = ToolboxKit.execShell("pm disable $packageName")
        if (res.success) {
            updateCachedEnabledState(packageName, false)
        } else {
            ToolboxKit.logFeatureError("冰箱", "冻结 $packageName 失败: ${res.output}")
        }
        return res
    }

    suspend fun unfreezeApp(packageName: String): ShellResult {
        val res = ToolboxKit.execShell("pm enable --user 0 $packageName || pm enable $packageName")
        if (res.success) {
            updateCachedEnabledState(packageName, true)
        } else {
            ToolboxKit.logFeatureError("冰箱", "解冻 $packageName 失败: ${res.output}")
        }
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
            val startRes = ToolboxKit.execShell(
                "am start --user 0 -n \"$(cmd package resolve-activity --brief --user 0 -c android.intent.category.LAUNCHER $packageName | tail -n 1)\"",
                log = false
            )
            if (!startRes.success || startRes.output.contains("Error:", ignoreCase = true)) {
                ToolboxKit.logFeatureError("冰箱", "启动 $packageName 失败: ${startRes.output}")
                throw IllegalStateException("未找到启动入口")
            }
        }
    }
}
