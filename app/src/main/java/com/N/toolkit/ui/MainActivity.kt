package com.N.toolkit.ui

import android.Manifest
import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.graphics.Outline
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolkit.R
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.PrivilegeMode
import com.N.toolkit.core.ThemeManager
import com.N.toolkit.databinding.ActivityMainBinding
import com.N.toolkit.features.global.GlobalSettingsFragment
import com.N.toolkit.features.icebox.IceBoxFragment
import com.N.toolkit.features.global.ToolboxMonitorService
import com.N.toolkit.features.perf.PerfStatsHolder
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var backCallback: OnBackPressedCallback
    private var currentTabId: Int = R.id.nav_toolbox
    private var detailOpen: Boolean = false
    private var detailCornerRadiusPx: Float = 0f
    private var lastPrivilegeRefreshTs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyToActivity(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ThemeManager.styleTextView(binding.tvHeaderTitle)
        ThemeManager.styleTextView(binding.tvDetailTitle)
        ThemeManager.styleTextView(binding.chipPrivilegeBadge, tabularNumbers = true)
        ThemeManager.styleTextView(binding.chipDetailPrivilegeBadge, tabularNumbers = true)

        setupDetailOutlineClipper()
        setupInsets()
        setupPredictiveBack()

        SpringMotion.attachPressBounce(binding.btnBackCard, 0.90f)
        binding.btnBackCard.setOnClickListener {
            SpringMotion.haptic(it)
            if (detailOpen) closeDetailLayer(animated = true)
        }

        SpringMotion.attachPressBounce(binding.btnSettingsCard, 0.90f)
        binding.btnSettingsCard.setOnClickListener {
            SpringMotion.haptic(it)
            openToolFragment(GlobalSettingsFragment(), "全局设置")
        }

        val openAuth = View.OnClickListener {
            SpringMotion.haptic(it)
            startActivity(Intent(this, AuthActivity::class.java))
        }
        binding.chipPrivilegeBadge.setOnClickListener(openAuth)
        binding.chipDetailPrivilegeBadge.setOnClickListener(openAuth)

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

        binding.floatingPillNav.setTabs(
            listOf(
                FloatingPillNavView.NavTab(R.id.nav_home, "概览", R.drawable.ic_nav_home),
                FloatingPillNavView.NavTab(R.id.nav_toolbox, "工具箱", R.drawable.ic_nav_toolbox),
                FloatingPillNavView.NavTab(R.id.nav_logs, "日志", R.drawable.ic_nav_logs)
            )
        ) { tabId ->
            currentTabId = tabId
            showRootTab(tabId)
        }

        currentTabId = savedInstanceState?.getInt(STATE_TAB_ID, R.id.nav_toolbox) ?: R.id.nav_toolbox
        binding.floatingPillNav.selectTab(currentTabId, animate = false, notify = false)
        showRootTab(currentTabId)

        if (savedInstanceState?.getBoolean(STATE_DETAIL_OPEN, false) == true &&
            supportFragmentManager.findFragmentById(R.id.detailFragmentContainer) != null
        ) {
            detailOpen = true
            binding.tvDetailTitle.text = savedInstanceState.getString(STATE_DETAIL_TITLE, "")
            binding.detailLayer.visibility = View.VISIBLE
            binding.detailScrim.visibility = View.VISIBLE
            binding.detailScrim.alpha = 0.36f
            backCallback.isEnabled = true
        } else {
            handleOpenToolIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenToolIntent(intent)
    }

    private fun handleOpenToolIntent(intent: Intent?) {
        if (intent?.getStringExtra(EXTRA_OPEN_TOOL) == "icebox") {
            intent.removeExtra(EXTRA_OPEN_TOOL)
            binding.root.post {
                openToolFragment(IceBoxFragment(), "冰箱")
            }
        }
    }

    private fun setupDetailOutlineClipper() {
        binding.detailLayer.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, detailCornerRadiusPx)
            }
        }
        binding.detailLayer.clipToOutline = true
    }

    private fun setDetailCornerRadius(px: Float) {
        if (detailCornerRadiusPx != px) {
            detailCornerRadiusPx = px
            binding.detailLayer.invalidateOutline()
        }
    }

    private fun setupInsets() {
        val basePillMargin = dp(12)
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topBar.setPadding(
                dp(20) + sysBars.left,
                dp(14) + sysBars.top,
                dp(20) + sysBars.right,
                dp(12)
            )
            binding.detailTopBar.setPadding(
                dp(20) + sysBars.left,
                dp(14) + sysBars.top,
                dp(20) + sysBars.right,
                dp(12)
            )
            val lp = binding.floatingPillNav.layoutParams as FrameLayout.LayoutParams
            lp.bottomMargin = sysBars.bottom + basePillMargin
            binding.floatingPillNav.layoutParams = lp
            binding.fragmentContainer.setPadding(sysBars.left, 0, sysBars.right, sysBars.bottom)
            binding.detailFragmentContainer.setPadding(sysBars.left, 0, sysBars.right, sysBars.bottom)
            insets
        }
    }

    private fun setupPredictiveBack() {
        val maxCornerPx = dp(28).toFloat()
        val maxShiftPx = dp(24).toFloat()
        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackStarted(backEvent: BackEventCompat) {
                binding.detailLayer.animate().cancel()
                binding.mainLayer.animate().cancel()
                binding.detailScrim.animate().cancel()
            }

            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                val p = backEvent.progress.coerceIn(0f, 1f)
                val scale = 1f - 0.11f * p
                val dir = if (backEvent.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                val w = binding.rootContainer.width.toFloat().coerceAtLeast(1f)

                binding.detailLayer.pivotX = w / 2f
                binding.detailLayer.pivotY = binding.detailLayer.height / 2f
                binding.detailLayer.scaleX = scale
                binding.detailLayer.scaleY = scale
                binding.detailLayer.translationX = dir * maxShiftPx * p
                setDetailCornerRadius(maxCornerPx * p)

                binding.detailScrim.alpha = 0.36f * (1f - p)
                binding.mainLayer.translationX = -w * 0.06f * (1f - p)
            }

            override fun handleOnBackCancelled() {
                val startCorner = detailCornerRadiusPx
                val w = binding.rootContainer.width.toFloat().coerceAtLeast(1f)
                binding.detailLayer.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationX(0f)
                    .setDuration(220L)
                    .setInterpolator(SpringMotion.SPRING_OVERSHOOT)
                    .start()
                binding.mainLayer.animate()
                    .translationX(-w * 0.06f)
                    .setDuration(200L)
                    .setInterpolator(SpringMotion.EMPHASIZED_DECELERATE)
                    .start()
                binding.detailScrim.animate()
                    .alpha(0.36f)
                    .setDuration(200L)
                    .start()
                ValueAnimator.ofFloat(startCorner, 0f).apply {
                    duration = 200L
                    addUpdateListener { setDetailCornerRadius(it.animatedValue as Float) }
                    start()
                }
            }

            override fun handleOnBackPressed() {
                if (detailOpen) {
                    closeDetailLayer(animated = true)
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB_ID, currentTabId)
        outState.putBoolean(STATE_DETAIL_OPEN, detailOpen)
        outState.putString(STATE_DETAIL_TITLE, binding.tvDetailTitle.text?.toString() ?: "")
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
        val now = System.currentTimeMillis()
        if (PrivilegeManager.state.value.mode == PrivilegeMode.NONE || now - lastPrivilegeRefreshTs > 15_000L) {
            lastPrivilegeRefreshTs = now
            lifecycleScope.launch {
                PrivilegeManager.refreshPrivilege()
            }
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
                val isAuthorized = state.mode != PrivilegeMode.NONE
                val bgAttr = if (isAuthorized) {
                    com.google.android.material.R.attr.colorPrimaryContainer
                } else {
                    com.google.android.material.R.attr.colorErrorContainer
                }
                val fgAttr = if (isAuthorized) {
                    com.google.android.material.R.attr.colorOnPrimaryContainer
                } else {
                    com.google.android.material.R.attr.colorOnErrorContainer
                }
                val bgList = ColorStateList.valueOf(ThemeManager.resolveColor(this@MainActivity, bgAttr))
                val fgColor = ThemeManager.resolveColor(this@MainActivity, fgAttr)
                binding.chipPrivilegeBadge.text = text
                binding.chipPrivilegeBadge.chipBackgroundColor = bgList
                binding.chipPrivilegeBadge.setTextColor(fgColor)
                binding.chipDetailPrivilegeBadge.text = text
                binding.chipDetailPrivilegeBadge.chipBackgroundColor = bgList
                binding.chipDetailPrivilegeBadge.setTextColor(fgColor)
            }
        }
    }

    /** 缓存并复用 3 个根标签 Fragment，实现零卡顿毫秒级切换 */
    private fun showRootTab(tabId: Int) {
        val tag = when (tabId) {
            R.id.nav_home -> TAG_HOME
            R.id.nav_logs -> TAG_LOGS
            else -> TAG_TOOLBOX
        }
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        listOf(TAG_HOME, TAG_TOOLBOX, TAG_LOGS).forEach { t ->
            fm.findFragmentByTag(t)?.let { existing ->
                if (t != tag && !existing.isHidden) tx.hide(existing)
            }
        }
        var target = fm.findFragmentByTag(tag)
        if (target == null) {
            target = when (tabId) {
                R.id.nav_home -> HomeFragment()
                R.id.nav_logs -> LogsFragment()
                else -> ToolboxFragment()
            }
            tx.add(R.id.fragmentContainer, target, tag)
        } else {
            tx.show(target)
        }
        tx.commitNowAllowingStateLoss()
    }

    /** 二级页面从右侧快速弹性滑入，底层主页保留并微幅视差左移 */
    fun openToolFragment(fragment: Fragment, title: String? = null) {
        binding.tvDetailTitle.text = title.orEmpty()
        supportFragmentManager.beginTransaction()
            .replace(R.id.detailFragmentContainer, fragment)
            .commit()

        detailOpen = true
        backCallback.isEnabled = true

        val w = binding.rootContainer.width.toFloat().takeIf { it > 0f }
            ?: resources.displayMetrics.widthPixels.toFloat()

        binding.detailLayer.animate().cancel()
        binding.mainLayer.animate().cancel()
        binding.detailScrim.animate().cancel()

        setDetailCornerRadius(0f)
        binding.detailLayer.scaleX = 1f
        binding.detailLayer.scaleY = 1f
        binding.detailLayer.translationX = w
        binding.detailLayer.alpha = 1f
        binding.detailLayer.visibility = View.VISIBLE

        binding.detailScrim.alpha = 0f
        binding.detailScrim.visibility = View.VISIBLE

        binding.detailLayer.animate()
            .translationX(0f)
            .setDuration(230L)
            .setInterpolator(SpringMotion.EMPHASIZED_DECELERATE)
            .start()

        binding.mainLayer.animate()
            .translationX(-w * 0.06f)
            .setDuration(230L)
            .setInterpolator(SpringMotion.EMPHASIZED_DECELERATE)
            .start()

        binding.detailScrim.animate()
            .alpha(0.36f)
            .setDuration(210L)
            .start()
    }

    private fun closeDetailLayer(animated: Boolean) {
        detailOpen = false
        backCallback.isEnabled = false

        val w = binding.rootContainer.width.toFloat().takeIf { it > 0f }
            ?: resources.displayMetrics.widthPixels.toFloat()

        fun finishCleanup() {
            binding.detailLayer.visibility = View.GONE
            binding.detailLayer.scaleX = 1f
            binding.detailLayer.scaleY = 1f
            binding.detailLayer.translationX = 0f
            binding.detailLayer.alpha = 1f
            setDetailCornerRadius(0f)
            binding.detailScrim.visibility = View.GONE
            binding.detailScrim.alpha = 0f
            binding.mainLayer.translationX = 0f
            supportFragmentManager.findFragmentById(R.id.detailFragmentContainer)?.let { f ->
                supportFragmentManager.beginTransaction().remove(f).commitAllowingStateLoss()
            }
        }

        if (!animated) {
            finishCleanup()
            return
        }

        binding.detailLayer.animate().cancel()
        binding.mainLayer.animate().cancel()
        binding.detailScrim.animate().cancel()

        binding.detailLayer.animate()
            .translationX(w)
            .alpha(0.85f)
            .setDuration(195L)
            .setInterpolator(SpringMotion.EMPHASIZED_ACCELERATE)
            .withEndAction { finishCleanup() }
            .start()

        binding.mainLayer.animate()
            .translationX(0f)
            .setDuration(210L)
            .setInterpolator(SpringMotion.EMPHASIZED_DECELERATE)
            .start()

        binding.detailScrim.animate()
            .alpha(0f)
            .setDuration(190L)
            .start()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        const val EXTRA_OPEN_TOOL = "extra_open_tool"
        private const val STATE_TAB_ID = "state_tab_id"
        private const val STATE_DETAIL_OPEN = "state_detail_open"
        private const val STATE_DETAIL_TITLE = "state_detail_title"
        private const val TAG_HOME = "tab_home"
        private const val TAG_TOOLBOX = "tab_toolbox"
        private const val TAG_LOGS = "tab_logs"
    }
}
