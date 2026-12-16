package com.toolbox.root.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.toolbox.root.R
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.core.PrivilegeMode
import com.toolbox.root.databinding.ActivityMainBinding
import com.toolbox.root.features.global.ToolboxMonitorService
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, 0)
            binding.bottomNav.setPadding(0, 0, 0, sysBars.bottom)
            insets
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            } else {
                startSilentMonitorService()
            }
        } else {
            startSilentMonitorService()
        }

        PrivilegeManager.init(this)
        observePrivilegeState()

        binding.chipPrivilegeBadge.setOnClickListener {
            startActivity(Intent(this, AuthActivity::class.java))
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> switchFragment(HomeFragment())
                R.id.nav_toolbox -> switchFragment(ToolboxFragment())
                R.id.nav_logs -> switchFragment(LogsFragment())
                else -> false
            }
        }

        if (savedInstanceState == null) {
            binding.bottomNav.selectedItemId = R.id.nav_toolbox
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startSilentMonitorService()
        }
    }

    private fun startSilentMonitorService() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, ToolboxMonitorService::class.java))
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            PrivilegeManager.refreshPrivilege()
        }
    }

    private fun observePrivilegeState() {
        lifecycleScope.launch {
            PrivilegeManager.state.collect { state ->
                val text = if (state.provider.isNotEmpty()) {
                    "${state.mode.label} · ${state.provider}"
                } else {
                    "${state.mode.label} · 点击授权"
                }
                binding.chipPrivilegeBadge.text = text
                val colorRes = when (state.mode) {
                    PrivilegeMode.ROOT -> R.color.badge_root
                    PrivilegeMode.SHIZUKU -> R.color.badge_shizuku
                    PrivilegeMode.ADB -> R.color.badge_adb
                    PrivilegeMode.NONE -> R.color.badge_none
                }
                binding.chipPrivilegeBadge.setChipBackgroundColorResource(colorRes)
            }
        }
    }

    fun openToolFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .addToBackStack(null)
            .commit()
    }

    private fun switchFragment(fragment: Fragment): Boolean {
        supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
        return true
    }
}
