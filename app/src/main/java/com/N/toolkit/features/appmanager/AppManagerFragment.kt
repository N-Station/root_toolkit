package com.N.toolkit.features.appmanager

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
import com.N.toolkit.R
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.PrivilegeMode
import com.N.toolkit.core.ThemeManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentAppManagerBinding
import com.N.toolkit.ui.SpringMotion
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

    /** 原生 MD3E 28dp 顶部圆角 BottomSheetDialog（拖条 + 真实图标 + 柔和危险色操作项） */
    private fun showAppActionSheet(app: AppInfoItem) {
        val ctx = requireContext()
        val drawable = runCatching { ctx.packageManager.getApplicationIcon(app.packageName) }.getOrNull()
        com.N.toolkit.ui.Md3BottomSheet.showActionSheet(
            context = ctx,
            title = app.appName,
            subtitle = app.packageName,
            headerDrawable = drawable,
            headerIconRes = if (drawable == null) R.drawable.ic_tool_apps else null,
            actions = listOf(
                com.N.toolkit.ui.Md3BottomSheet.ActionItem(
                    if (app.isEnabled) "冻结应用" else "解冻应用",
                    R.drawable.ic_tool_apps
                ) { runShellAction { AppManagerHelper.setAppEnabled(app.packageName, !app.isEnabled) } },
                com.N.toolkit.ui.Md3BottomSheet.ActionItem(
                    if (app.isSuspended) "取消暂停 (Unsuspend)" else "暂停运行 (Suspend)",
                    R.drawable.ic_tool_scheduler
                ) { runShellAction { AppManagerHelper.setAppSuspended(app.packageName, !app.isSuspended) } },
                com.N.toolkit.ui.Md3BottomSheet.ActionItem(
                    "提取 APK 到下载目录",
                    R.drawable.ic_tool_partition
                ) { extractApk(app) },
                com.N.toolkit.ui.Md3BottomSheet.ActionItem(
                    "生成系统应用模块 (priv-app)",
                    R.drawable.ic_tool_misc
                ) { buildSystemModule(app, asPrivApp = true) },
                com.N.toolkit.ui.Md3BottomSheet.ActionItem(
                    "生成系统应用模块 (system/app)",
                    R.drawable.ic_tool_misc
                ) { buildSystemModule(app, asPrivApp = false) },
                com.N.toolkit.ui.Md3BottomSheet.ActionItem(
                    "卸载应用",
                    R.drawable.ic_tool_misc,
                    isDanger = true
                ) { confirmAndUninstall(app) }
            )
        )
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

    private fun runShellAction(block: suspend () -> com.N.toolkit.core.ShellResult) {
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
                .setMessage("模块已保存至 Download/RootToolkit/modules/，是否立即通过 Root 刷入？")
                .setPositiveButton("立即刷入") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        val res = AppManagerHelper.flashModuleViaRoot(cacheZipPath)
                        toast(if (res.success) "刷入成功，重启生效" else "刷入失败: ${res.output}")
                    }
                }
                .setNegativeButton("仅保存", null)
                .show()
        } else {
            toast("模块已保存至 Download/RootToolkit/modules/")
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
