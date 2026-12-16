package com.N.toolbox.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.N.toolbox.R
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.PrivilegeMode
import com.N.toolbox.databinding.ActivityMainBinding
import com.N.toolbox.features.global.ToolboxMonitorService
import com.N.toolbox.features.perf.PerfStatsHolder
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var backCallback: OnBackPressedCallback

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

        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (supportFragmentManager.backStackEntryCount > 0) {
                    supportFragmentManager.popBackStack()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
        supportFragmentManager.addOnBackStackChangedListener {
            backCallback.isEnabled = supportFragmentManager.backStackEntryCount > 0
        }

        PerfStatsHolder.registerSyncReceiver(this)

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
            val intent = Intent(this, ToolboxMonitorService::class.java).apply {
                action = ToolboxMonitorService.ACTION_REQUEST_SYNC
            }
            ContextCompat.startForegroundService(this, intent)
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
            .setCustomAnimations(
                android.R.anim.fade_in,
                android.R.anim.fade_out,
                android.R.anim.fade_in,
                android.R.anim.fade_out
            )
            .replace(R.id.fragmentContainer, fragment)
            .addToBackStack(null)
            .commit()
    }

    private fun switchFragment(fragment: Fragment): Boolean {
        supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
        return true
    }
}
