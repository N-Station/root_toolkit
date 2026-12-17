package com.N.toolbox.features.icebox

import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.N.toolbox.R
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentIceboxBinding
import com.N.toolbox.features.appmanager.AppInfoItem
import com.N.toolbox.xposed.XposedConfigManager
import com.N.toolbox.xposed.XposedHookRegistry
import com.N.toolbox.xposed.XposedStatus
import com.N.toolbox.xposed.hooks.IceBoxAutoUnfreezeHook
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch

class IceBoxFragment : Fragment() {
    private var _binding: FragmentIceboxBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: IceBoxAdapter
    private var allManagedApps: List<AppInfoItem> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentIceboxBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = IceBoxAdapter(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            onClick = { app -> onAppCardClick(app) },
            onLongClick = { app -> showAppActionDialog(app) }
        )
        binding.recyclerIceBox.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerIceBox.adapter = adapter

        binding.swipeRefresh.setOnRefreshListener { reloadManagedApps() }
        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnFreezeAll.setOnClickListener { freezeAllRunning() }
        binding.btnAddApp.setOnClickListener { showAddAppDialog() }
        binding.btnSettings.setOnClickListener { showSettingsDialog() }

        updateLspStatusBadge()
        reloadManagedApps()
    }

    override fun onResume() {
        super.onResume()
        updateLspStatusBadge()
        if (allManagedApps.isNotEmpty()) {
            reloadManagedApps()
        }
    }

    private fun updateLspStatusBadge() {
        val active = XposedStatus.isModuleActive()
        binding.tvLspStatus.text = if (active) "LSPosed 已激活" else "LSPosed 未激活"
        val colorRes = if (active) R.color.badge_root else R.color.text_secondary
        binding.tvLspStatus.setTextColor(ContextCompat.getColor(requireContext(), colorRes))
    }

    private fun reloadManagedApps() {
        if (!binding.swipeRefresh.isRefreshing) {
            binding.progressBar.visibility = View.VISIBLE
        }
        viewLifecycleOwner.lifecycleScope.launch {
            allManagedApps = IceBoxHelper.loadManagedApps(requireContext())
            binding.progressBar.visibility = View.GONE
            binding.swipeRefresh.isRefreshing = false
            updateSummary()
            applyFilter()
        }
    }

    private fun updateSummary() {
        val total = allManagedApps.size
        val frozen = allManagedApps.count { !it.isEnabled }
        val running = total - frozen
        binding.tvSummary.text = "共 $total 个 · $frozen 个已冻结"
        binding.btnFreezeAll.text = if (running > 0) "一键冻结 ($running)" else "已全部冻结"
        binding.btnFreezeAll.isEnabled = running > 0
    }

    private fun applyFilter() {
        val query = binding.etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val filtered = allManagedApps.filter { app ->
            query.isEmpty() ||
                app.appName.lowercase().contains(query) ||
                app.packageName.lowercase().contains(query)
        }
        adapter.submitList(filtered)
        binding.tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.tvEmpty.text = if (allManagedApps.isEmpty()) {
            "冰箱列表为空，点击「添加应用」加入"
        } else {
            "无匹配应用"
        }
    }

    private fun onAppCardClick(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            IceBoxHelper.unfreezeAndLaunch(requireContext(), app.packageName)
                .onSuccess {
                    if (!app.isEnabled) {
                        reloadManagedApps()
                    }
                }
                .onFailure { err ->
                    toast(err.message ?: "启动失败")
                }
        }
    }

    private fun showAppActionDialog(app: AppInfoItem) {
        val actions = arrayOf(
            if (app.isEnabled) "冻结" else "解冻",
            "创建桌面图标",
            "移出冰箱"
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("${app.appName}\n${app.packageName}")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> toggleFreeze(app)
                    1 -> pinSingleShortcut(app)
                    2 -> removeFromFridge(app)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun toggleFreeze(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = if (app.isEnabled) {
                IceBoxHelper.freezeApp(app.packageName)
            } else {
                IceBoxHelper.unfreezeApp(app.packageName)
            }
            toast(if (res.success) (if (app.isEnabled) "已冻结 ${app.appName}" else "已解冻 ${app.appName}") else "操作失败: ${res.output}")
            if (res.success) reloadManagedApps()
        }
    }

    private fun pinSingleShortcut(app: AppInfoItem) {
        IceBoxHelper.pinAppShortcut(requireContext(), app)
            .onFailure { err -> toast(err.message ?: "创建桌面图标失败") }
    }

    private fun removeFromFridge(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            if (!app.isEnabled) {
                IceBoxHelper.unfreezeApp(app.packageName)
            }
            IceBoxHelper.removeManagedPackage(requireContext(), app.packageName)
            toast("已将 ${app.appName} 移出冰箱")
            reloadManagedApps()
        }
    }

    private fun freezeAllRunning() {
        viewLifecycleOwner.lifecycleScope.launch {
            val count = IceBoxHelper.freezeAllRunning(allManagedApps)
            toast(if (count > 0) "已冻结 $count 个应用" else "列表内应用已全部冻结")
            reloadManagedApps()
        }
    }

    private fun showAddAppDialog() {
        val managedSet = allManagedApps.map { it.packageName }.toSet()
        val selfPkg = requireContext().packageName
        var showSystem = false

        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 0)
        }
        val etSearch = EditText(requireContext()).apply {
            hint = "搜索应用名或包名"
            setPadding(24, 20, 24, 20)
        }
        val swSystem = MaterialSwitch(requireContext()).apply {
            text = "显示系统应用"
            isChecked = false
        }
        val swipeRefresh = SwipeRefreshLayout(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.52f).toInt()
            )
        }
        val rv = RecyclerView(requireContext())
        swipeRefresh.addView(rv)
        container.addView(etSearch)
        container.addView(swSystem)
        container.addView(swipeRefresh)

        lateinit var dialog: androidx.appcompat.app.AlertDialog
        val selectorHandle = ToolboxKit.setupAppSelector(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            recyclerView = rv,
            searchInput = etSearch,
            swipeRefresh = swipeRefresh,
            baseFilter = { app ->
                app.packageName != selfPkg &&
                    app.packageName !in managedSet &&
                    (showSystem || !app.isSystem)
            }
        ) { app ->
            dialog.dismiss()
            viewLifecycleOwner.lifecycleScope.launch {
                val ok = IceBoxHelper.addManagedPackage(requireContext(), app.packageName)
                if (ok) {
                    toast("已添加 ${app.appName}")
                    if (IceBoxHelper.isAutoShortcutsEnabled(requireContext())) {
                        pinSingleShortcut(app)
                    }
                    reloadManagedApps()
                } else {
                    toast("添加失败，请检查 Root 权限")
                }
            }
        }

        swSystem.setOnCheckedChangeListener { _, isChecked ->
            showSystem = isChecked
            selectorHandle.refilter()
        }

        dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("添加应用到冰箱")
            .setView(container)
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSettingsDialog() {
        val autoShortcuts = IceBoxHelper.isAutoShortcutsEnabled(requireContext())
        val items = arrayOf(
            "保留桌面图标：${if (autoShortcuts) "已开启" else "已关闭"}",
            "批量创建桌面图标 (${allManagedApps.size})",
            "LSPosed 扩展定制",
            "导出诊断日志"
        )
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("极简冰箱设置")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val next = !autoShortcuts
                        IceBoxHelper.setAutoShortcutsEnabled(requireContext(), next)
                        toast(if (next) "已开启保留桌面图标" else "已关闭保留桌面图标")
                    }
                    1 -> startBatchShortcutWizard(0)
                    2 -> showLspConfigDialog()
                    3 -> exportLog()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun startBatchShortcutWizard(index: Int) {
        if (allManagedApps.isEmpty()) {
            toast("冰箱列表为空")
            return
        }
        if (index >= allManagedApps.size) {
            toast("桌面图标创建流程已结束")
            return
        }
        val app = allManagedApps[index]
        val isLast = index == allManagedApps.lastIndex
        val nextBtn = if (isLast) "创建最后一个" else "创建并准备下一个"
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("创建桌面图标 (${index + 1}/${allManagedApps.size})")
            .setMessage("当前应用：${app.appName}\n\n若点击添加到主屏幕无反应，可按住系统弹窗中的图标直接拖到桌面。")
            .setPositiveButton(nextBtn) { _, _ ->
                pinSingleShortcut(app)
                if (!isLast) {
                    startBatchShortcutWizard(index + 1)
                }
            }
            .setNeutralButton("跳过") { _, _ ->
                if (!isLast) startBatchShortcutWizard(index + 1)
            }
            .setNegativeButton("结束", null)
            .show()
    }

    private fun showLspConfigDialog() {
        viewLifecycleOwner.lifecycleScope.launch {
            val snapshot = XposedConfigManager.loadConfig(requireContext())
            val scroll = ScrollView(requireContext())
            val root = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 24, 48, 12)
            }
            scroll.addView(root)

            val active = XposedStatus.isModuleActive()
            val tvStatus = TextView(requireContext()).apply {
                text = if (active) {
                    "模块状态：已激活（修改配置实时生效）"
                } else {
                    "模块状态：未激活（请在 LSPosed 中勾选「系统框架」与 RootToolbox）"
                }
                textSize = 13f
                setPadding(0, 0, 0, 20)
            }
            root.addView(tvStatus)

            val moduleSwitches = LinkedHashMap<String, MaterialSwitch>()
            for (module in XposedHookRegistry.modules) {
                val sw = MaterialSwitch(requireContext()).apply {
                    text = module.displayName
                    isChecked = snapshot.isHookEnabled(module.id, module.defaultEnabled)
                }
                val tvDesc = TextView(requireContext()).apply {
                    text = module.description
                    textSize = 12f
                    setPadding(0, 0, 0, 16)
                }
                moduleSwitches[module.id] = sw
                root.addView(sw)
                root.addView(tvDesc)
            }

            val etFreezeDelay = addLabeledNumberInput(
                root,
                "自动回冻延迟（秒）",
                snapshot.getLong(
                    IceBoxAutoUnfreezeHook.KEY_FREEZE_DELAY_SEC,
                    IceBoxAutoUnfreezeHook.DEFAULT_FREEZE_DELAY_SEC
                ).toString()
            )
            val etRetryDelay = addLabeledNumberInput(
                root,
                "前台顺延间隔（秒）",
                snapshot.getLong(
                    IceBoxAutoUnfreezeHook.KEY_FOREGROUND_RETRY_SEC,
                    IceBoxAutoUnfreezeHook.DEFAULT_FOREGROUND_RETRY_SEC
                ).toString()
            )
            val etDebounce = addLabeledNumberInput(
                root,
                "重复触发防抖（毫秒）",
                snapshot.getLong(
                    IceBoxAutoUnfreezeHook.KEY_DEBOUNCE_MS,
                    IceBoxAutoUnfreezeHook.DEFAULT_DEBOUNCE_MS
                ).toString()
            )
            val swVerbose = MaterialSwitch(requireContext()).apply {
                text = "输出详细 Xposed 日志"
                isChecked = snapshot.getBoolean(IceBoxAutoUnfreezeHook.KEY_VERBOSE_LOG, true)
            }
            root.addView(swVerbose)

            MaterialAlertDialogBuilder(requireContext())
                .setTitle("LSPosed 扩展定制")
                .setView(scroll)
                .setPositiveButton("保存") { _, _ ->
                    val freezeSec = etFreezeDelay.text?.toString()?.trim()?.toLongOrNull()
                        ?.coerceIn(10L, 3600L) ?: IceBoxAutoUnfreezeHook.DEFAULT_FREEZE_DELAY_SEC
                    val retrySec = etRetryDelay.text?.toString()?.trim()?.toLongOrNull()
                        ?.coerceIn(10L, 1800L) ?: IceBoxAutoUnfreezeHook.DEFAULT_FOREGROUND_RETRY_SEC
                    val debounceMs = etDebounce.text?.toString()?.trim()?.toLongOrNull()
                        ?.coerceIn(500L, 60_000L) ?: IceBoxAutoUnfreezeHook.DEFAULT_DEBOUNCE_MS

                    val updates = LinkedHashMap<String, String>()
                    moduleSwitches.forEach { (id, sw) ->
                        updates["hook.$id.enabled"] = sw.isChecked.toString()
                    }
                    updates[IceBoxAutoUnfreezeHook.KEY_FREEZE_DELAY_SEC] = freezeSec.toString()
                    updates[IceBoxAutoUnfreezeHook.KEY_FOREGROUND_RETRY_SEC] = retrySec.toString()
                    updates[IceBoxAutoUnfreezeHook.KEY_DEBOUNCE_MS] = debounceMs.toString()
                    updates[IceBoxAutoUnfreezeHook.KEY_VERBOSE_LOG] = swVerbose.isChecked.toString()

                    viewLifecycleOwner.lifecycleScope.launch {
                        val ok = XposedConfigManager.updateEntries(requireContext(), updates)
                        toast(if (ok) "LSPosed 配置已保存并实时生效" else "保存失败，请检查 Root 权限")
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun addLabeledNumberInput(parent: LinearLayout, label: String, initialValue: String): EditText {
        val tv = TextView(requireContext()).apply {
            text = label
            textSize = 13f
            setPadding(0, 8, 0, 4)
        }
        val et = EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(initialValue)
        }
        parent.addView(tv)
        parent.addView(et)
        return et
    }

    private fun exportLog() {
        viewLifecycleOwner.lifecycleScope.launch {
            IceBoxHelper.exportDiagnosticLog(requireContext())
                .onSuccess { path -> toast("日志已导出: $path") }
                .onFailure { err ->
                    ToolboxKit.logFeatureError("极简冰箱日志导出", err.message)
                    toast("导出失败: ${err.message}")
                }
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
