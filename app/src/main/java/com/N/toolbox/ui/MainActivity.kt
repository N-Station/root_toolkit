package com.N.toolbox.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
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
import com.N.toolbox.core.ThemeManager
import com.N.toolbox.databinding.ActivityMainBinding
import com.N.toolbox.features.global.ToolboxMonitorService
import com.N.toolbox.features.perf.PerfStatsHolder
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var backCallback: OnBackPressedCallback
    private var currentTabId: Int = R.id.nav_toolbox

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyToActivity(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ThemeManager.styleTextView(binding.tvHeaderTitle)
        ThemeManager.styleTextView(binding.chipPrivilegeBadge, tabularNumbers = true)

        val basePillMargin = dp(12)
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topBar.setPadding(
                dp(20) + sysBars.left,
                dp(14) + sysBars.top,
                dp(20) + sysBars.right,
                dp(12)
            )
            val lp = binding.floatingPillNav.layoutParams as FrameLayout.LayoutParams
            lp.bottomMargin = sysBars.bottom + basePillMargin
            binding.floatingPillNav.layoutParams = lp
            binding.fragmentContainer.setPadding(sysBars.left, 0, sysBars.right, sysBars.bottom)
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
            updateChromeForBackStack()
        }

        binding.btnBack.setOnClickListener {
            if (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStack()
            }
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

        binding.floatingPillNav.setTabs(
            listOf(
                FloatingPillNavView.NavTab(R.id.nav_home, "概览", R.drawable.ic_nav_home),
                FloatingPillNavView.NavTab(R.id.nav_toolbox, "工具箱", R.drawable.ic_nav_toolbox),
                FloatingPillNavView.NavTab(R.id.nav_logs, "日志", R.drawable.ic_nav_logs)
            )
        ) { tabId ->
            currentTabId = tabId
            when (tabId) {
                R.id.nav_home -> switchFragment(HomeFragment())
                R.id.nav_toolbox -> switchFragment(ToolboxFragment())
                R.id.nav_logs -> switchFragment(LogsFragment())
            }
        }

        currentTabId = savedInstanceState?.getInt(STATE_TAB_ID, R.id.nav_toolbox) ?: R.id.nav_toolbox
        binding.floatingPillNav.selectTab(currentTabId, animate = false, notify = false)
        if (savedInstanceState == null) {
            when (currentTabId) {
                R.id.nav_home -> switchFragment(HomeFragment())
                R.id.nav_logs -> switchFragment(LogsFragment())
                else -> switchFragment(ToolboxFragment())
            }
        }
        updateChromeForBackStack()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB_ID, currentTabId)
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
                    "${state.mode.label} · 授权"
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

    private fun updateChromeForBackStack() {
        val inSubPage = supportFragmentManager.backStackEntryCount > 0
        backCallback.isEnabled = inSubPage
        binding.btnBack.visibility = if (inSubPage) View.VISIBLE else View.GONE
        binding.floatingPillNav.visibility = if (inSubPage) View.GONE else View.VISIBLE
        if (!inSubPage) {
            binding.tvHeaderTitle.text = "RootToolbox"
        }
    }

    fun openToolFragment(fragment: Fragment, title: String? = null) {
        if (!title.isNullOrBlank()) {
            binding.tvHeaderTitle.text = title
        }
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                android.R.anim.fade_in,
                android.R.anim.fade_out,
                android.R.anim.fade_in,
                android.R.anim.fade_out
            )
            .replace(R.id.fragmentContainer, fragment)
            .addToBackStack(title)
            .commit()
    }

    private fun switchFragment(fragment: Fragment): Boolean {
        supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commit()
        updateChromeForBackStack()
        return true
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val STATE_TAB_ID = "state_tab_id"
    }
}
