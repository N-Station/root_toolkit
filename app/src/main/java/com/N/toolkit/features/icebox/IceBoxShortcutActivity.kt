package com.N.toolkit.features.icebox

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.PrivilegeMode
import com.N.toolkit.core.ToolboxKit
import kotlinx.coroutines.launch

/**
 * 桌面快捷方式启动中转页：若目标应用处于冻结态则先 Root 解冻，再直接启动目标应用并退出。
 */
class IceBoxShortcutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pkg = intent?.getStringExtra(IceBoxHelper.EXTRA_PACKAGE_NAME)?.trim().orEmpty()
        if (pkg.isEmpty()) {
            finish()
            return
        }

        lifecycleScope.launch {
            try {
                PrivilegeManager.init(applicationContext)
                if (PrivilegeManager.state.value.mode == PrivilegeMode.NONE) {
                    PrivilegeManager.refreshPrivilege()
                }
                IceBoxHelper.unfreezeAndLaunch(this@IceBoxShortcutActivity, pkg)
                    .onFailure { err ->
                        ToolboxKit.logFeatureError("极简冰箱快捷启动", err.message)
                        Toast.makeText(
                            this@IceBoxShortcutActivity,
                            "解冻启动失败: ${err.message}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
            } finally {
                finish()
            }
        }
    }
}
