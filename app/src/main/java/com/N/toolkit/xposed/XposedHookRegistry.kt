package com.N.toolkit.xposed

import com.N.toolkit.xposed.hooks.IceBoxAutoUnfreezeHook

object XposedHookRegistry {
    val modules: List<XposedHookModule> = listOf(
        IceBoxAutoUnfreezeHook()
    )
}
