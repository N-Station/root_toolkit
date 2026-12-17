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
        // 后续新增其他 system_server Hook 可直接在此按包名分发挂载
        IceBoxAutoUnfreezeHook().onLoadPackage(lpparam)
    }

    companion object {
        private const val TARGET_PACKAGE = "android"
    }
}
