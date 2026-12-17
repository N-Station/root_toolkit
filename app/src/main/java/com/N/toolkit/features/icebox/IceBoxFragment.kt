package com.N.toolkit.features.icebox

import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.N.toolkit.core.ThemeManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentIceboxBinding
import com.N.toolkit.features.appmanager.AppInfoItem
import com.N.toolkit.xposed.XposedConfigManager
import com.N.toolkit.xposed.XposedStatus
import com.N.toolkit.xposed.hooks.IceBoxAutoUnfreezeHook
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch

class IceBoxFragment : Fragment() {
    private var _binding: FragmentIceboxBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: IceBoxAdapter
    private var allManagedApps: List<AppInfoItem> = emptyList()
    private var searchQuery: String = ""

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentIceboxBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = IceBoxAdapter(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            onClick = { onAppCardClick(it) },
            onLongClick = { showAppActionDialog(it) }
        )
        binding.recyclerIceBox.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerIceBox.adapter = adapter

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                renderFilteredList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnAddApp.setOnClickListener { showAddAppDialog() }
        binding.btnFreezeAll.setOnClickListener { freezeAllRunning() }
        binding.btnSettings.setOnClickListener { showAutoRefreezeDialog() }

        updateHookStatus()
        reloadManagedApps()
    }

    override fun onResume() {
        super.onResume()
        updateHookStatus()
    }

    private fun updateHookStatus() {
        if (_binding == null) return
        val active = XposedStatus.isModuleActive()
        binding.tvLspStatus.text = if (active) "自动回冻已激活" else "自动回冻未激活"
        val attr = if (active) com.google.android.material.R.attr.colorPrimary
        else com.google.android.material.R.attr.colorOnSurfaceVariant
        binding.tvLspStatus.setTextColor(ThemeManager.resolveColor(requireContext(), attr))
    }

    private fun reloadManagedApps() {
        viewLifecycleOwner.lifecycleScope.launch {
            allManagedApps = IceBoxHelper.loadManagedApps(requireContext())
            renderFilteredList()
        }
    }

    private fun renderFilteredList() {
        if (_binding == null) return
        val frozenCount = allManagedApps.count { !it.isEnabled }
        binding.tvCount.text = "已冻结 $frozenCount / ${allManagedApps.size}"
        val filtered = if (searchQuery.isEmpty()) allManagedApps else {
            val q = searchQuery.lowercase()
            allManagedApps.filter { it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
        }
        adapter.submitList(filtered)
        binding.tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.tvEmpty.text = if (allManagedApps.isEmpty()) "列表为空" else "无匹配应用"
    }

    private fun onAppCardClick(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            IceBoxHelper.unfreezeAndLaunch(requireContext(), app.packageName)
                .onSuccess { if (!app.isEnabled) reloadManagedApps() }
                .onFailure { toast(it.message ?: "启动失败") }
        }
    }

    private fun showAppActionDialog(app: AppInfoItem) {
        val actions = arrayOf(if (app.isEnabled) "冻结" else "解冻", "移出冰箱")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("${app.appName}\n${app.packageName}")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> toggleFreeze(app)
                    1 -> removeFromFridge(app)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun toggleFreeze(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            val res = if (app.isEnabled) IceBoxHelper.freezeApp(app.packageName) else IceBoxHelper.unfreezeApp(app.packageName)
            if (res.success) reloadManagedApps() else toast("操作失败，详情见日志")
        }
    }

    private fun removeFromFridge(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            if (!app.isEnabled) IceBoxHelper.unfreezeApp(app.packageName)
            IceBoxHelper.removeManagedPackage(requireContext(), app.packageName)
            reloadManagedApps()
        }
    }

    private fun freezeAllRunning() {
        viewLifecycleOwner.lifecycleScope.launch {
            val count = IceBoxHelper.freezeAllRunning(allManagedApps)
            toast(if (count > 0) "已冻结 $count 个应用" else "无待冻结应用")
            reloadManagedApps()
        }
    }

    private fun showAddAppDialog() {
        val existing = allManagedApps.map { it.packageName }.toSet()
        ToolboxKit.showAppPickerDialog(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            title = "添加应用",
            baseFilter = { it.packageName !in existing }
        ) { picked ->
            viewLifecycleOwner.lifecycleScope.launch {
                IceBoxHelper.addManagedPackage(requireContext(), picked.packageName)
                IceBoxHelper.freezeApp(picked.packageName)
                reloadManagedApps()
            }
        }
    }

    private fun showAutoRefreezeDialog() {
        viewLifecycleOwner.lifecycleScope.launch {
            val snapshot = XposedConfigManager.loadConfig(requireContext())
            val root = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 20, 48, 8)
            }
            val swEnabled = MaterialSwitch(requireContext()).apply {
                text = "启用自动回冻"
                isChecked = snapshot.isHookEnabled(IceBoxAutoUnfreezeHook.HOOK_ID, true)
            }
            root.addView(swEnabled)

            val etFreezeDelay = addNumberInput(
                root,
                "回冻延迟（秒）",
                snapshot.getLong(IceBoxAutoUnfreezeHook.KEY_FREEZE_DELAY_SEC, IceBoxAutoUnfreezeHook.DEFAULT_FREEZE_DELAY_SEC).toString()
            )
            val etRetryDelay = addNumberInput(
                root,
                "前台顺延（秒）",
                snapshot.getLong(IceBoxAutoUnfreezeHook.KEY_FOREGROUND_RETRY_SEC, IceBoxAutoUnfreezeHook.DEFAULT_FOREGROUND_RETRY_SEC).toString()
            )
            val etDebounce = addNumberInput(
                root,
                "防抖（毫秒）",
                snapshot.getLong(IceBoxAutoUnfreezeHook.KEY_DEBOUNCE_MS, IceBoxAutoUnfreezeHook.DEFAULT_DEBOUNCE_MS).toString()
            )

            MaterialAlertDialogBuilder(requireContext())
                .setTitle("自动回冻")
                .setView(root)
                .setPositiveButton("保存") { _, _ ->
                    val updates = mapOf(
                        "hook.${IceBoxAutoUnfreezeHook.HOOK_ID}.enabled" to swEnabled.isChecked.toString(),
                        IceBoxAutoUnfreezeHook.KEY_FREEZE_DELAY_SEC to (etFreezeDelay.text?.toString()?.trim()?.toLongOrNull()?.coerceIn(10L, 3600L) ?: IceBoxAutoUnfreezeHook.DEFAULT_FREEZE_DELAY_SEC).toString(),
                        IceBoxAutoUnfreezeHook.KEY_FOREGROUND_RETRY_SEC to (etRetryDelay.text?.toString()?.trim()?.toLongOrNull()?.coerceIn(10L, 1800L) ?: IceBoxAutoUnfreezeHook.DEFAULT_FOREGROUND_RETRY_SEC).toString(),
                        IceBoxAutoUnfreezeHook.KEY_DEBOUNCE_MS to (etDebounce.text?.toString()?.trim()?.toLongOrNull()?.coerceIn(500L, 60_000L) ?: IceBoxAutoUnfreezeHook.DEFAULT_DEBOUNCE_MS).toString()
                    )
                    viewLifecycleOwner.lifecycleScope.launch {
                        val ok = XposedConfigManager.updateEntries(requireContext(), updates)
                        toast(if (ok) "已保存" else "保存失败")
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun addNumberInput(parent: LinearLayout, label: String, value: String): EditText {
        parent.addView(TextView(requireContext()).apply {
            text = label
            textSize = 13f
            setPadding(0, 12, 0, 2)
        })
        return EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(value)
            parent.addView(this)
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
