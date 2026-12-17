package com.N.toolkit.features.icebox

/**
 * 冰箱 Hook 进程与 UI 进程之间的轻量状态同步契约。
 * Hook 在自动解冻/自动回冻完成后主动通知 UI，UI 直接更新本地状态，不再回查 PackageManager。
 */
object IceBoxStateSync {
    const val ACTION_PACKAGE_STATE_CHANGED = "com.N.toolkit.action.ICEBOX_PACKAGE_STATE_CHANGED"
    const val EXTRA_PACKAGE = "package_name"
    const val EXTRA_ENABLED = "enabled"
}
