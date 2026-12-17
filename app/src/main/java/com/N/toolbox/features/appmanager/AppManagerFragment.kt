package com.N.toolbox.features.appmanager

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.N.toolbox.R
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.PrivilegeMode
import com.N.toolbox.core.ThemeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentAppManagerBinding
import com.N.toolbox.ui.SpringMotion
import kotlinx.coroutines.launch

class AppManagerFragment : Fragment() {
    private var _binding: FragmentAppManagerBinding? = null
    private val binding get() = _binding!!

    private var currentTab = 0
    private lateinit var appSelector: ToolboxKit.AppSelectorHandle

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAppManagerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        ThemeManager.applyExpressiveTypography(binding.root)

        binding.etSearch.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(
                ThemeManager.resolveColor(
                    ctx,
                    com.google.android.material.R.attr.colorSurfaceContainerHigh
                )
            )
        }

        appSelector = ToolboxKit.setupAppSelector(
            context = ctx,
            scope = viewLifecycleOwner.lifecycleScope,
            recyclerView = binding.recyclerApps,
            searchInput = binding.etSearch,
            progressBar = binding.progressBar,
            baseFilter = { app ->
                when (currentTab) {
                    0 -> !app.isSystem
                    1 -> app.isSystem
                    2 -> !app.isEnabled || app.isSuspended
                    else -> true
                }
            }
        ) { app ->
            showAppActionSheet(app)
        }

        binding.segAppTabs.setTabs(listOf("用户", "系统", "冻结", "全部"), 0) { idx ->
            currentTab = idx
            appSelector.refilter()
        }
    }

    private fun reloadApps() {
        appSelector.reload()
    }

    private data class SheetAction(
        val label: String,
        @DrawableRes val iconRes: Int,
        val isDanger: Boolean = false,
        val onClick: () -> Unit
    )

    /** 原生 MD3E 28dp 顶部圆角 BottomSheetDialog（拖条 + 真实图标 + 圆底图标操作项） */
    private fun showAppActionSheet(app: AppInfoItem) {
        val ctx = requireContext()
        val dialog = BottomSheetDialog(ctx)

        val surfaceBg = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerLow)
        val onSurface = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVar = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primaryContainer = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorPrimaryContainer)
        val onPrimaryContainer = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val errorColor = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorError, 0xFFB3261E.toInt())
        val errorContainer = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorErrorContainer, 0xFFF9DEDC.toInt())
        val itemSurface = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorSurfaceContainer)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(24))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = dp(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(surfaceBg)
            }
        }

        // 顶部拖动条
        val handle = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(onSurfaceVar)
                alpha = 90
            }
        }
        root.addView(handle)

        // 应用信息头（真实图标 + 名称 + 包名）
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), dp(14))
        }
        val ivIcon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            val drawable = runCatching { ctx.packageManager.getApplicationIcon(app.packageName) }.getOrNull()
            if (drawable != null) setImageDrawable(drawable) else setImageResource(R.drawable.ic_tool_apps)
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(14)
            }
        }
        val tvName = TextView(ctx).apply {
            text = app.appName
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            ThemeManager.styleTextView(this)
        }
        val tvPkg = TextView(ctx).apply {
            text = app.packageName
            setTextColor(onSurfaceVar)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            ThemeManager.styleTextView(this)
        }
        titleCol.addView(tvName)
        titleCol.addView(tvPkg)
        header.addView(ivIcon)
        header.addView(titleCol)
        root.addView(header)

        val actions = listOf(
            SheetAction(if (app.isEnabled) "冻结应用" else "解冻应用", R.drawable.ic_tool_apps) {
                runShellAction { AppManagerHelper.setAppEnabled(app.packageName, !app.isEnabled) }
            },
            SheetAction(if (app.isSuspended) "取消暂停 (Unsuspend)" else "暂停运行 (Suspend)", R.drawable.ic_tool_scheduler) {
                runShellAction { AppManagerHelper.setAppSuspended(app.packageName, !app.isSuspended) }
            },
            SheetAction("提取 APK 到下载目录", R.drawable.ic_tool_partition) {
                extractApk(app)
            },
            SheetAction("生成系统应用模块 (priv-app)", R.drawable.ic_tool_misc) {
                buildSystemModule(app, asPrivApp = true)
            },
            SheetAction("生成系统应用模块 (system/app)", R.drawable.ic_tool_misc) {
                buildSystemModule(app, asPrivApp = false)
            },
            SheetAction("卸载应用", R.drawable.ic_tool_misc, isDanger = true) {
                confirmAndUninstall(app)
            }
        )

        actions.forEachIndexed { idx, act ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = dp(8)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(if (act.isDanger) errorContainer else itemSurface)
                }
            }
            val iconCircle = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (act.isDanger) errorColor else primaryContainer)
                }
            }
            val iv = ImageView(ctx).apply {
                setImageResource(act.iconRes)
                imageTintList = ColorStateList.valueOf(if (act.isDanger) Color.WHITE else onPrimaryContainer)
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
            }
            iconCircle.addView(iv)

            val tv = TextView(ctx).apply {
                text = act.label
                setTextColor(if (act.isDanger) errorColor else onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                }
                ThemeManager.styleTextView(this)
            }
            row.addView(iconCircle)
            row.addView(tv)
            SpringMotion.attachPressSquish(row, 0.97f, 0.95f)
            row.setOnClickListener { v ->
                SpringMotion.haptic(v)
                dialog.dismiss()
                act.onClick()
            }
            root.addView(row)
        }

        dialog.setContentView(root)
        (root.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
        dialog.show()
    }

    private fun confirmAndUninstall(app: AppInfoItem) {
        val options = arrayOf(
            "自动模式（按优先级执行）",
            "User 卸载 (pm uninstall --user 0)",
            "完全卸载 (pm uninstall)",
            "模块覆盖移除 (.replace)"
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("卸载 ${app.appName}")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> viewLifecycleOwner.lifecycleScope.launch {
                        val res = AppManagerHelper.uninstallApp(app.packageName)
                        if (res.success) {
                            toast("卸载成功")
                            reloadApps()
                        } else if (app.isSystem) {
                            AppManagerHelper.generateForceRemoveModule(requireContext(), app)
                                .onSuccess { promptFlashIfRoot(it, "已降级生成覆盖移除模块") }
                                .onFailure { toast("卸载与生成模块均失败: ${it.message}") }
                        } else {
                            toast("卸载失败: ${res.output}")
                        }
                    }
                    1 -> viewLifecycleOwner.lifecycleScope.launch {
                        val res = AppManagerHelper.uninstallAppUser(app.packageName)
                        toast(if (res.success) "User 卸载成功" else "卸载失败: ${res.output}")
                        if (res.success) reloadApps()
                    }
                    2 -> viewLifecycleOwner.lifecycleScope.launch {
                        val res = AppManagerHelper.uninstallAppDirect(app.packageName)
                        if (res.success) {
                            toast("完全卸载成功")
                            reloadApps()
                        } else {
                            handleUninstallFallback(app, res.output)
                        }
                    }
                    3 -> viewLifecycleOwner.lifecycleScope.launch {
                        AppManagerHelper.generateForceRemoveModule(requireContext(), app)
                            .onSuccess { promptFlashIfRoot(it, "覆盖移除模块已生成") }
                            .onFailure { toast("生成失败: ${it.message}") }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleUninstallFallback(app: AppInfoItem, errorOut: String) {
        if (!app.isSystem) {
            toast("卸载失败: $errorOut")
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("常规卸载失败")
            .setMessage("系统分区可能为只读 (RO)，是否生成 Systemless 强制覆盖移除模块 (.replace)？\n\n原因: $errorOut")
            .setPositiveButton("生成覆盖模块") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    AppManagerHelper.generateForceRemoveModule(requireContext(), app)
                        .onSuccess { cacheZipPath ->
                            promptFlashIfRoot(cacheZipPath, "覆盖移除模块已生成")
                        }
                        .onFailure { toast("生成失败: ${it.message}") }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun runShellAction(block: suspend () -> com.N.toolbox.core.ShellResult) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = block()
            toast(if (res.success) "操作成功" else "失败: ${res.output}")
            if (res.success) reloadApps()
        }
    }

    private fun extractApk(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            toast("正在提取...")
            AppManagerHelper.extractApk(requireContext(), app)
                .onSuccess { toast("已保存: $it") }
                .onFailure { toast("提取失败: ${it.message}") }
        }
    }

    private fun buildSystemModule(app: AppInfoItem, asPrivApp: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            toast("正在打包模块...")
            AppManagerHelper.generateSystemModule(requireContext(), app, asPrivApp)
                .onSuccess { cacheZipPath ->
                    promptFlashIfRoot(cacheZipPath, "模块已生成")
                }
                .onFailure { toast("生成失败: ${it.message}") }
        }
    }

    private fun promptFlashIfRoot(cacheZipPath: String, title: String) {
        if (PrivilegeManager.state.value.mode == PrivilegeMode.ROOT) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setMessage("模块已保存至 Download/RootToolbox/modules/，是否立即通过 Root 刷入？")
                .setPositiveButton("立即刷入") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        val res = AppManagerHelper.flashModuleViaRoot(cacheZipPath)
                        toast(if (res.success) "刷入成功，重启生效" else "刷入失败: ${res.output}")
                    }
                }
                .setNegativeButton("仅保存", null)
                .show()
        } else {
            toast("模块已保存至 Download/RootToolbox/modules/")
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
