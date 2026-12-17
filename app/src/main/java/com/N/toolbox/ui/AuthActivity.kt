package com.N.toolbox.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ThemeManager
import com.N.toolbox.databinding.ActivityAuthBinding
import kotlinx.coroutines.launch

class AuthActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAuthBinding

    private val adbScript = "adb shell \"pm grant com.N.toolbox android.permission.WRITE_SECURE_SETTINGS; appops set com.N.toolbox SYSTEM_ALERT_WINDOW allow; appops set com.N.toolbox GET_USAGE_STATS allow; nohup app_process -Djava.class.path=$(pm path com.N.toolbox | head -n1 | cut -d: -f2) /system/bin com.N.toolbox.core.AdbShellDaemon >/dev/null 2>&1 &\""

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyToActivity(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityAuthBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ThemeManager.applyExpressiveTypography(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.tvAdbCommand.text = adbScript

        binding.btnAuthRoot.setOnClickListener {
            toast("正在探测 Root...")
            PrivilegeManager.requestRoot()
        }

        binding.btnAuthShizuku.setOnClickListener {
            toast("正在请求 Shizuku 授权...")
            PrivilegeManager.requestShizuku()
        }

        binding.btnCopyAdbCmd.setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("adb_auth_script", adbScript))
            toast("已复制 ADB 命令")
        }

        binding.btnAuthAdb.setOnClickListener {
            PrivilegeManager.requestAdbMode()
            lifecycleScope.launch {
                val st = PrivilegeManager.refreshPrivilege()
                toast(if (st.adbGranted) "已检测到 ADB 授权" else "尚未检测到 ADB 授权，请先执行上方命令")
            }
        }

        lifecycleScope.launch {
            PrivilegeManager.state.collect { state ->
                val providerText = if (state.provider.isNotEmpty()) " (${state.provider})" else ""
                binding.tvCurrentMode.text = "当前激活: ${state.mode.label}$providerText"
                binding.tvCurrentDetail.text = state.detail

                binding.tvRootStatus.text = if (state.rootAvailable) "已就绪" else "未授权"
                binding.tvShizukuStatus.text = if (state.shizukuAvailable) "已授权" else "未连接"
                binding.tvAdbStatus.text = when {
                    state.adbDaemonAlive -> "守护进程已连接 (UID 2000)"
                    state.adbGranted -> "仅基础设置权限 · 请执行下方命令启动守护进程"
                    else -> "未启动 · 复制执行下方命令："
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            PrivilegeManager.refreshPrivilege(forceResetRoot = true)
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
