package com.toolbox.root.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.databinding.ActivityAuthBinding
import kotlinx.coroutines.launch

class AuthActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAuthBinding

    private val adbScript = """
        # 1. 授予修改全球系统设置权限 (NTP / 去感叹号 / 私人DNS)
        adb shell pm grant com.toolbox.root android.permission.WRITE_SECURE_SETTINGS
        # 2. (可选) 若需使用 Shizuku 完整 Shell 能力，可执行：
        adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh
    """.trimIndent()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityAuthBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.tvAdbCommand.text = adbScript

        binding.btnAuthRoot.setOnClickListener {
            toast("正在重新探测 Root (APatch/KSU/Magisk)...")
            PrivilegeManager.requestRoot()
        }

        binding.btnAuthShizuku.setOnClickListener {
            toast("正在请求 Shizuku 授权...")
            PrivilegeManager.requestShizuku()
        }

        binding.btnCopyAdbCmd.setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("adb_auth_script", adbScript))
            toast("已复制 ADB 授权脚本到剪贴板")
        }

        binding.btnAuthAdb.setOnClickListener {
            PrivilegeManager.requestAdbMode()
            lifecycleScope.launch {
                val st = PrivilegeManager.refreshPrivilege()
                toast(if (st.adbGranted) "已检测到 ADB WRITE_SECURE_SETTINGS 授权" else "尚未检测到 ADB 授权，请先执行上方命令")
            }
        }

        lifecycleScope.launch {
            PrivilegeManager.state.collect { state ->
                val providerText = if (state.provider.isNotEmpty()) " (${state.provider})" else ""
                binding.tvCurrentMode.text = "当前激活: ${state.mode.label}$providerText"
                binding.tvCurrentDetail.text = state.detail

                binding.tvRootStatus.text = if (state.rootAvailable) {
                    "状态: 已就绪 · 点击可强制切换并重连 Root 管道"
                } else {
                    "状态: 未授权 · 请在 APatch / KernelSU / Magisk 中允许本应用获取 Root"
                }

                binding.tvShizukuStatus.text = if (state.shizukuAvailable) {
                    "状态: 已授权并就绪 · 点击切换为 Shizuku 模式"
                } else {
                    "状态: 未连接 · 请先启动 Shizuku 服务后点击授权"
                }

                binding.tvAdbStatus.text = if (state.adbGranted) {
                    "状态: 已授予 WRITE_SECURE_SETTINGS（支持直接修改系统设置）"
                } else {
                    "状态: 未授权 · 在电脑或无线调试终端执行以下脚本："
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
