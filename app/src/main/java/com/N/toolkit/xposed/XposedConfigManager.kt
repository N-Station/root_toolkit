package com.N.toolkit.xposed

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 应用进程侧 LSPosed 配置管理器。
 * 仅持久化在应用私有 SharedPreferences 中，零外部文件写入；
 * Hook 进程通过 XposedConfigProvider 直接读取实时状态。
 */
object XposedConfigManager {
    const val PREFS_NAME = "xposed_hook_prefs"

    suspend fun loadConfig(context: Context): XposedConfigSnapshot = withContext(Dispatchers.IO) {
        XposedConfigSnapshot(loadLocalMap(context))
    }

    suspend fun saveConfig(context: Context, values: Map<String, String>): Boolean = withContext(Dispatchers.IO) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        editor.clear()
        values.forEach { (k, v) ->
            val safeKey = k.trim()
            if (safeKey.isNotEmpty()) editor.putString(safeKey, v.trim())
        }
        editor.commit()
    }

    suspend fun updateEntries(context: Context, updates: Map<String, String>): Boolean {
        val current = loadLocalMap(context).toMutableMap()
        current.putAll(updates)
        return saveConfig(context, current)
    }

    suspend fun setHookEnabled(context: Context, hookId: String, enabled: Boolean): Boolean =
        updateEntries(context, mapOf("hook.$hookId.enabled" to enabled.toString()))

    private fun loadLocalMap(context: Context): Map<String, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val out = LinkedHashMap<String, String>()
        prefs.all.forEach { (k, v) ->
            if (v != null) out[k] = v.toString()
        }
        return out
    }
}
