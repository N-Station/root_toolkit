package com.N.toolbox.xposed

import com.N.toolbox.xposed.hooks.IceBoxAutoUnfreezeHook

object XposedHookRegistry {
    val modules: List<XposedHookModule> = listOf(
        IceBoxAutoUnfreezeHook()
    )
}
