package com.N.toolbox.xposed

import java.io.File

/**
 * 只读配置快照，供 Hook 进程（如 system_server）零依赖读取定制参数。
 */
class XposedConfigSnapshot(private val values: Map<String, String>) {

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
 * Hook 进程侧配置读取器。
 * 直接读取 /data/system/root_toolkit_xposed.conf（644 权限），按 lastModified 缓存，
 * 避免 XSharedPreferences 跨版本权限问题且不依赖任何应用层类。
 */
object XposedConfigReader {
    const val CONFIG_PATH = "/data/system/root_toolkit_xposed.conf"

    @Volatile
    private var lastModified: Long = -1L

    @Volatile
    private var cachedSnapshot: XposedConfigSnapshot = XposedConfigSnapshot(emptyMap())

    fun readSnapshot(): XposedConfigSnapshot {
        return try {
            val file = File(CONFIG_PATH)
            if (!file.exists() || !file.canRead()) {
                cachedSnapshot = XposedConfigSnapshot(emptyMap())
                lastModified = -1L
                return cachedSnapshot
            }
            val mod = file.lastModified()
            if (mod != lastModified) {
                val parsed = parseLines(file.readLines(Charsets.UTF_8))
                cachedSnapshot = XposedConfigSnapshot(parsed)
                lastModified = mod
            }
            cachedSnapshot
        } catch (_: Throwable) {
            cachedSnapshot
        }
    }

    fun parseLines(lines: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            val key = line.substring(0, idx).trim()
            val value = line.substring(idx + 1).trim()
            if (key.isNotEmpty()) {
                map[key] = value
            }
        }
        return map
    }
}
