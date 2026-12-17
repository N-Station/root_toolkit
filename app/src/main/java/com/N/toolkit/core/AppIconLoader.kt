package com.N.toolkit.core

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import com.N.toolkit.features.appmanager.AppInfoItem
import java.util.concurrent.ConcurrentHashMap

/**
 * 全局应用图标解析与内存缓存工具（统一复用，避免多模块重复实现）。
 */
object AppIconLoader {
    private val cache = ConcurrentHashMap<String, Drawable>()

    fun getCached(packageName: String): Drawable? = cache[packageName]

    fun remove(packageName: String) {
        cache.remove(packageName)
    }

    fun clear() {
        cache.clear()
    }

    fun load(context: Context, packageName: String, sourceDir: String = ""): Drawable? {
        cache[packageName]?.let { return it }
        val pm = context.applicationContext.packageManager
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        val resolved = try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, flags)
            }
            info.loadIcon(pm)
        } catch (_: Exception) {
            null
        } ?: if (sourceDir.isNotEmpty()) {
            try {
                @Suppress("DEPRECATION")
                val pkgInfo = pm.getPackageArchiveInfo(sourceDir, 0)
                val appInfo = pkgInfo?.applicationInfo
                if (appInfo != null) {
                    appInfo.sourceDir = sourceDir
                    appInfo.publicSourceDir = sourceDir
                    appInfo.loadIcon(pm)
                } else null
            } catch (_: Exception) {
                null
            }
        } else null

        if (resolved != null) {
            cache[packageName] = resolved
        }
        return resolved
    }

    fun preload(context: Context, items: List<AppInfoItem>) {
        val appCtx = context.applicationContext
        for (item in items) {
            if (!cache.containsKey(item.packageName)) {
                load(appCtx, item.packageName, item.sourceDir)
            }
        }
    }
}
