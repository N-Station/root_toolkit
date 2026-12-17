package com.N.toolkit.xposed

import com.N.toolkit.xposed.hooks.IceBoxAutoUnfreezeHook
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * RootToolkit 统一 LSPosed 模块入口（assets/xposed_init 指向此类）。
 */
class XposedEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return
        IceBoxAutoUnfreezeHook().onLoadPackage(lpparam)
    }

    companion object {
        private const val TARGET_PACKAGE = "android"
    }
}
