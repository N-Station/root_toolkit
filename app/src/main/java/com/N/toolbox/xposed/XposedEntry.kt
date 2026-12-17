package com.N.toolbox.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * RootToolkit 统一 LSPosed 模块入口（assets/xposed_init 指向此类）。
 * 负责：
 * 1. 自检探针 Hook（com.N.toolbox 进程内将 XposedStatus.isModuleActive 置为 true）；
 * 2. 按作用域与配置分发至 XposedHookRegistry 中各独立模块，单个模块异常互不影响。
 */
class XposedEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName == SELF_PACKAGE) {
            hookSelfStatus(lpparam)
        }

        val config = XposedConfigReader.readSnapshot()
        for (module in XposedHookRegistry.modules) {
            if (module.targetPackages.isNotEmpty() && lpparam.packageName !in module.targetPackages) {
                continue
            }
            if (!module.dynamicToggle && !config.isHookEnabled(module.id, module.defaultEnabled)) {
                continue
            }
            try {
                module.onLoadPackage(lpparam, config)
            } catch (t: Throwable) {
                XposedBridge.log("RootToolkit-Xposed [${module.id}] 加载异常: ${t.message}")
            }
        }
    }

    private fun hookSelfStatus(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                XposedStatus::class.java.name,
                lpparam.classLoader,
                "isModuleActive",
                XC_MethodReplacement.returnConstant(true)
            )
        } catch (t: Throwable) {
            XposedBridge.log("RootToolkit-Xposed 自检探针挂载失败: ${t.message}")
        }
    }

    companion object {
        private const val SELF_PACKAGE = "com.N.toolbox"
    }
}
