package com.N.toolbox.features.misc

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.quicksettings.TileService
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.PrivilegeMode
import com.N.toolbox.core.ToolboxKit

object KeepScreenOnHelper {
    private const val PREFS = "misc_tools_prefs"
    private const val KEY_ORIG_TIMEOUT = "orig_screen_off_timeout"
    private const val DISABLED_TIMEOUT_MS = Int.MAX_VALUE.toLong()
    private const val DISABLE_THRESHOLD_MS = 1_000_000_000L
    private const val DEFAULT_TIMEOUT_MS = 60_000L

    suspend fun readCurrentTimeoutMs(context: Context): Long {
        val raw = ToolboxKit.readSystemSetting(context, Settings.System.SCREEN_OFF_TIMEOUT)
        return raw.toLongOrNull() ?: 0L
    }

    suspend fun isEnabled(context: Context): Boolean {
        return readCurrentTimeoutMs(context) >= DISABLE_THRESHOLD_MS
    }

    suspend fun setEnabled(context: Context, enable: Boolean): Boolean {
        if (PrivilegeManager.state.value.mode == PrivilegeMode.NONE) {
            PrivilegeManager.refreshPrivilege()
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ok = if (enable) {
            val current = readCurrentTimeoutMs(context)
            if (current in 5_000L until DISABLE_THRESHOLD_MS) {
                prefs.edit().putLong(KEY_ORIG_TIMEOUT, current).apply()
            }
            ToolboxKit.putSystemSetting(
                context,
                Settings.System.SCREEN_OFF_TIMEOUT,
                DISABLED_TIMEOUT_MS.toString()
            )
        } else {
            val saved = prefs.getLong(KEY_ORIG_TIMEOUT, DEFAULT_TIMEOUT_MS)
            val restoreMs = if (saved in 5_000L until DISABLE_THRESHOLD_MS) saved else DEFAULT_TIMEOUT_MS
            ToolboxKit.putSystemSetting(
                context,
                Settings.System.SCREEN_OFF_TIMEOUT,
                restoreMs.toString()
            )
        }

        if (!ok) {
            ToolboxKit.logFeatureError(
                "禁用自动熄屏",
                "写入 screen_off_timeout 失败，当前权限: ${PrivilegeManager.state.value.mode.label}"
            )
        } else {
            requestTileUpdate(context)
        }
        return ok
    }

    fun formatTimeoutLabel(timeoutMs: Long): String {
        return when {
            timeoutMs >= DISABLE_THRESHOLD_MS -> "已禁用自动熄屏"
            timeoutMs >= 60_000L -> "当前超时 ${timeoutMs / 60_000L} 分钟"
            timeoutMs > 0L -> "当前超时 ${timeoutMs / 1000L} 秒"
            else -> "当前超时 未知"
        }
    }

    fun requestTileUpdate(context: Context) {
        try {
            TileService.requestListeningState(
                context,
                ComponentName(context, KeepScreenOnTileService::class.java)
            )
        } catch (_: Throwable) {
        }
    }
}
