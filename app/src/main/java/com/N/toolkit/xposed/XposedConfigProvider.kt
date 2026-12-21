package com.N.toolkit.xposed

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * 进程间只读配置通道（零外部文件落地）。
 * 仅允许 system_server (UID 1000)、root (UID 0) 或应用自身读取。
 */
class XposedConfigProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callingUid = Binder.getCallingUid()
        if (callingUid != Process.SYSTEM_UID && callingUid != 0 && callingUid != Process.myUid()) {
            return null
        }
        if (method != METHOD_GET_CONFIG) return null
        val ctx = context ?: return null
        val out = Bundle()

        val hookPrefs = ctx.getSharedPreferences(XposedConfigManager.PREFS_NAME, Context.MODE_PRIVATE)
        val entries = Bundle()
        hookPrefs.all.forEach { (k, v) ->
            if (v != null) entries.putString(k, v.toString())
        }
        out.putBundle(EXTRA_ENTRIES, entries)

        val iceboxPrefs = ctx.getSharedPreferences(ICEBOX_PREFS_NAME, Context.MODE_PRIVATE)
        val pkgs = iceboxPrefs.getStringSet(ICEBOX_KEY_PACKAGES, emptySet())
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        out.putStringArrayList(EXTRA_ICEBOX_PACKAGES, ArrayList(pkgs))
        return out
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "com.N.toolkit.xposed.config"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY")
        const val METHOD_GET_CONFIG = "get_config"
        const val EXTRA_ENTRIES = "entries"
        const val EXTRA_ICEBOX_PACKAGES = "icebox_packages"
        const val ICEBOX_PREFS_NAME = "icebox_prefs"
        const val ICEBOX_KEY_PACKAGES = "managed_packages"

        /** 配置或冰箱受管列表落盘后主动通知 system_server 侧 ContentObserver 异步刷新。 */
        fun notifyChanged(context: Context) {
            try {
                (context.applicationContext ?: context).contentResolver.notifyChange(CONTENT_URI, null)
            } catch (_: Throwable) {
            }
        }
    }
}
