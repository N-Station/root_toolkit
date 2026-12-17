package com.N.toolkit.xposed

import android.app.AndroidAppHelper
import android.content.Context

/**
 * system_server 内可用的系统 Context（缓存，避免每次 Hook 触发重复反射）。
 */
internal object XposedSystemContext {
    @Volatile
    private var cached: Context? = null

    fun get(): Context? {
        cached?.let { return it }
        val ctx = AndroidAppHelper.currentApplication() ?: try {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null)
            at.getMethod("getSystemContext").invoke(thread) as? Context
        } catch (_: Throwable) {
            null
        }
        if (ctx != null) cached = ctx
        return ctx
    }
}
