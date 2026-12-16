package com.N.toolbox.features.misc

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.N.toolbox.core.PrivilegeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class KeepScreenOnTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        PrivilegeManager.init(this)
    }

    override fun onStartListening() {
        super.onStartListening()
        scope.launch {
            val enabled = KeepScreenOnHelper.isEnabled(this@KeepScreenOnTileService)
            applyTileState(enabled)
        }
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val target = !KeepScreenOnHelper.isEnabled(this@KeepScreenOnTileService)
            val ok = KeepScreenOnHelper.setEnabled(this@KeepScreenOnTileService, target)
            if (ok) {
                applyTileState(target)
            } else {
                val actual = KeepScreenOnHelper.isEnabled(this@KeepScreenOnTileService)
                applyTileState(actual)
                Toast.makeText(this@KeepScreenOnTileService, "切换失败，详情见日志", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun applyTileState(enabled: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "禁用自动熄屏"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (enabled) "已开启" else "已关闭"
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
