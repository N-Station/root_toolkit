package com.toolbox.root.features.appmanager

data class AppInfoItem(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val targetSdk: Int,
    val isSystem: Boolean,
    val isEnabled: Boolean,
    val isSuspended: Boolean,
    val sourceDir: String,
    val splitDirs: List<String>
)
