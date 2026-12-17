package com.N.toolkit.xposed

import android.app.AndroidAppHelper
import android.net.Uri
import android.os.SystemClock

/**
 * 只读配置快照，供 Hook 进程（如 system_server）零文件依赖读取主进程配置。
 */
class XposedConfigSnapshot(
    private val values: Map<String, String>,
    val iceboxPackages: Set<String> = emptySet()
) {
    fun isHookEnabled(hookId: String, defaultEnabled: Boolean = true): Boolean =
        getBoolean("hook.$hookId.enabled", defaultEnabled)

    fun getString(key: String, defaultValue: String): String =
        values[key] ?: defaultValue

    fun getBoolean(key: String, defaultValue: Boolean): Boolean {
        val raw = values[key]?.trim()?.lowercase() ?: return defaultValue
        return when (raw) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> defaultValue
        }
    }

    fun getInt(key: String, defaultValue: Int, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): Int {
        val parsed = values[key]?.trim()?.toIntOrNull() ?: return defaultValue
        return parsed.coerceIn(min, max)
    }

    fun getLong(key: String, defaultValue: Long, min: Long = Long.MIN_VALUE, max: Long = Long.MAX_VALUE): Long {
        val parsed = values[key]?.trim()?.toLongOrNull() ?: return defaultValue
        return parsed.coerceIn(min, max)
    }

    fun asMap(): Map<String, String> = values
}

/**
 * Hook 进程侧轻量配置客户端：直接通过 ContentProvider 与主进程通信，不在磁盘乱放文件。
 * 使用短 TTL 内存缓存降低 Binder IPC 频次与 CPU 开销。
 */
object XposedConfigReader {
    private val PROVIDER_URI: Uri = Uri.parse("content://com.N.toolkit.xposed.config")
    private const val METHOD_GET_CONFIG = "get_config"
    private const val EXTRA_ENTRIES = "entries"
    private const val EXTRA_ICEBOX_PACKAGES = "icebox_packages"
    private const val CACHE_TTL_MS = 2_000L

    @Volatile
    private var lastFetchElapsedMs: Long = -CACHE_TTL_MS

    @Volatile
    private var cachedSnapshot: XposedConfigSnapshot = XposedConfigSnapshot(emptyMap())

    fun readSnapshot(forceRefresh: Boolean = false): XposedConfigSnapshot {
        val now = SystemClock.elapsedRealtime()
        if (!forceRefresh && now - lastFetchElapsedMs < CACHE_TTL_MS) {
            return cachedSnapshot
        }
        return try {
            val cr = AndroidAppHelper.currentApplication()?.contentResolver ?: return cachedSnapshot
            val res = cr.call(PROVIDER_URI, METHOD_GET_CONFIG, null, null) ?: return cachedSnapshot
            val map = LinkedHashMap<String, String>()
            val entries = res.getBundle(EXTRA_ENTRIES)
            if (entries != null) {
                for (key in entries.keySet()) {
                    entries.getString(key)?.let { map[key] = it }
                }
            }
            val pkgs = res.getStringArrayList(EXTRA_ICEBOX_PACKAGES)
                ?.filter { it.isNotBlank() }
                ?.toSet()
                ?: emptySet()
            XposedConfigSnapshot(map, pkgs).also {
                cachedSnapshot = it
                lastFetchElapsedMs = now
            }
        } catch (_: Throwable) {
            cachedSnapshot
        }
    }
}
