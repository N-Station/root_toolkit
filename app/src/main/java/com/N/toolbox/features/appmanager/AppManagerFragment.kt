package com.N.toolbox.features.appmanager

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.PrivilegeMode
import com.N.toolbox.databinding.FragmentAppManagerBinding
import kotlinx.coroutines.launch

class AppManagerFragment : Fragment() {
    private var _binding: FragmentAppManagerBinding? = null
    private val binding get() = _binding!!

    private var allApps: List<AppInfoItem> = emptyList()
    private var currentTab = 0
    private var searchQuery = ""
    private lateinit var adapter: AppAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAppManagerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = AppAdapter(requireContext().packageManager, viewLifecycleOwner.lifecycleScope) { app ->
            showAppActionDialog(app)
        }
        binding.recyclerApps.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerApps.adapter = adapter

        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                applyFilter()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        reloadApps()
    }

    private fun reloadApps() {
        binding.progressBar.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            allApps = AppManagerHelper.loadApps(requireContext())
            binding.progressBar.visibility = View.GONE
            applyFilter()
        }
    }

    private fun applyFilter() {
        val filtered = allApps.filter { app ->
            val matchTab = when (currentTab) {
                0 -> !app.isSystem
                1 -> app.isSystem
                2 -> !app.isEnabled || app.isSuspended
                else -> true
            }
            val matchQuery = searchQuery.isEmpty() ||
                app.appName.lowercase().contains(searchQuery) ||
                app.packageName.lowercase().contains(searchQuery)
            matchTab && matchQuery
        }
        adapter.submitList(filtered)
    }

    private fun showAppActionDialog(app: AppInfoItem) {
        val actions = arrayOf(
            if (app.isEnabled) "冻结" else "解冻",
            if (app.isSuspended) "取消暂停 (Unsuspend)" else "暂停运行 (Suspend)",
            "卸载应用",
            "提取 APK 到下载目录",
            "生成系统应用模块 (priv-app)",
            "生成系统应用模块 (system/app)"
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("${app.appName}\n${app.packageName}")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> runShellAction { AppManagerHelper.setAppEnabled(app.packageName, !app.isEnabled) }
                    1 -> runShellAction { AppManagerHelper.setAppSuspended(app.packageName, !app.isSuspended) }
                    2 -> confirmAndUninstall(app)
                    3 -> extractApk(app)
                    4 -> buildSystemModule(app, asPrivApp = true)
                    5 -> buildSystemModule(app, asPrivApp = false)
                }
            }
            .setNegativeButton("取消", null)
            .show()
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

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
