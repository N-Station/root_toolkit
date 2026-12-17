package com.N.toolkit.xposed

import de.robv.android.xposed.callbacks.XC_LoadPackage

interface XposedHookModule {
    val id: String
    val displayName: String
    val description: String
    val targetPackages: Set<String>
    val defaultEnabled: Boolean
        get() = true
    val dynamicToggle: Boolean
        get() = true

    fun onLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam, config: XposedConfigSnapshot)
}
