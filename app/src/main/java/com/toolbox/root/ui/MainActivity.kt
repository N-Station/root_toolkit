package com.toolbox.root.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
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
            }
        }

        PrivilegeManager.initShizukuListeners()
        observePrivilegeState()

        binding.tvPrivilegeBadge.setOnClickListener {
            PrivilegeManager.requestUpgrade()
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
                    state.mode.label
                }
                binding.tvPrivilegeBadge.text = text
                val bgColor = when (state.mode) {
                    PrivilegeMode.ROOT -> Color.parseColor("#1B5E20")
                    PrivilegeMode.ADB -> Color.parseColor("#0D47A1")
                    PrivilegeMode.NONE -> Color.parseColor("#B71C1C")
                }
                binding.tvPrivilegeBadge.setBackgroundColor(bgColor)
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
