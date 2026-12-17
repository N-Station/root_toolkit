package com.N.toolbox.xposed

import android.content.Context
import com.N.toolbox.core.ToolboxKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 应用进程侧 LSPosed 配置管理器。
 * 与 XposedConfigReader 物理分离，避免 system_server 误加载应用层特权/UI 类。
 * 写入时同时落盘到 SharedPreferences 与 /data/system/root_toolkit_xposed.conf (644)，实现免重启热生效。
 */
object XposedConfigManager {
    private const val PREFS_NAME = "xposed_hook_prefs"

    suspend fun loadConfig(context: Context): XposedConfigSnapshot = withContext(Dispatchers.IO) {
        val local = loadLocalMap(context)
        val systemText = readSystemConfigText()
        if (systemText != null) {
            val parsed = XposedConfigReader.parseLines(systemText.lines())
            if (parsed.isNotEmpty()) {
                saveLocalMap(context, parsed)
                return@withContext XposedConfigSnapshot(parsed)
            }
        }
        XposedConfigSnapshot(local)
    }

    suspend fun saveConfig(context: Context, values: Map<String, String>): Boolean = withContext(Dispatchers.IO) {
        saveLocalMap(context, values)
        val content = buildString {
            appendLine("# RootToolkit LSPosed Config")
            values.entries.sortedBy { it.key }.forEach { (k, v) ->
                val safeKey = k.trim().replace("\n", "").replace("=", "")
                val safeVal = v.trim().replace("\n", "")
                if (safeKey.isNotEmpty()) {
                    appendLine("$safeKey=$safeVal")
                }
            }
        }
        val cmd = if (values.isEmpty()) {
            ": > ${XposedConfigReader.CONFIG_PATH} && chmod 644 ${XposedConfigReader.CONFIG_PATH}"
        } else {
            "cat << 'XPOSED_CONF_EOF' > ${XposedConfigReader.CONFIG_PATH}\n$content" +
                "XPOSED_CONF_EOF\nchmod 644 ${XposedConfigReader.CONFIG_PATH}"
        }
        val res = ToolboxKit.execShell(cmd, log = false)
        if (!res.success) {
            ToolboxKit.logFeatureError("LSPosed配置", res.output)
        }
        res.success
    }

    suspend fun updateEntries(context: Context, updates: Map<String, String>): Boolean {
        val current = loadConfig(context).asMap().toMutableMap()
        current.putAll(updates)
        return saveConfig(context, current)
    }

    suspend fun setHookEnabled(context: Context, hookId: String, enabled: Boolean): Boolean =
        updateEntries(context, mapOf("hook.$hookId.enabled" to enabled.toString()))

    private suspend fun readSystemConfigText(): String? {
        try {
            val f = File(XposedConfigReader.CONFIG_PATH)
            if (f.exists() && f.canRead()) {
                return f.readText(Charsets.UTF_8)
            }
        } catch (_: Exception) {
        }
        val res = ToolboxKit.execShell("cat ${XposedConfigReader.CONFIG_PATH} 2>/dev/null", log = false)
        return if (res.success && res.output.isNotBlank()) res.output else null
    }

    private fun loadLocalMap(context: Context): Map<String, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val out = LinkedHashMap<String, String>()
        prefs.all.forEach { (k, v) ->
            if (v != null) out[k] = v.toString()
        }
        return out
    }

    private fun saveLocalMap(context: Context, values: Map<String, String>) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        editor.clear()
        values.forEach { (k, v) -> editor.putString(k, v) }
        editor.commit()
    }
}
