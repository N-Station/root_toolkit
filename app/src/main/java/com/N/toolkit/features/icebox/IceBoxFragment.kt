package com.N.toolkit.features.icebox

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentIceboxBinding
import com.N.toolkit.features.appmanager.AppInfoItem
import com.N.toolkit.xposed.XposedConfigManager
import com.N.toolkit.xposed.hooks.IceBoxAutoUnfreezeHook
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class IceBoxFragment : Fragment() {
    private var _binding: FragmentIceboxBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: IceBoxAdapter
    private var allManagedApps: List<AppInfoItem> = emptyList()
    private var suppressSwitch = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentIceboxBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = IceBoxAdapter(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            onClick = { onAppClick(it) },
            onLongClick = { showAppActionDialog(it) }
        )
        binding.recyclerIceBox.layoutManager = GridLayoutManager(requireContext(), 4)
        binding.recyclerIceBox.adapter = adapter

        binding.btnAddApp.setOnClickListener { showAddAppDialog() }
        binding.btnFreezeAll.setOnClickListener { freezeAllRunning() }
        binding.btnSaveAuto.setOnClickListener { saveAutoConfig() }
        binding.swAutoRefreeze.setOnCheckedChangeListener { _, _ ->
            if (!suppressSwitch) saveAutoConfig()
        }

        loadAutoConfig()
        reloadManagedApps()
    }

    private fun loadAutoConfig() {
        viewLifecycleOwner.lifecycleScope.launch {
            val snap = XposedConfigManager.loadConfig(requireContext())
            if (_binding == null) return@launch
            suppressSwitch = true
            binding.swAutoRefreeze.isChecked = snap.isHookEnabled(IceBoxAutoUnfreezeHook.HOOK_ID, true)
            suppressSwitch = false
            binding.etFreezeDelay.setText(
                snap.getLong(IceBoxAutoUnfreezeHook.KEY_FREEZE_DELAY_SEC, IceBoxAutoUnfreezeHook.DEFAULT_FREEZE_DELAY_SEC).toString()
            )
            binding.etRetryDelay.setText(
                snap.getLong(IceBoxAutoUnfreezeHook.KEY_FOREGROUND_RETRY_SEC, IceBoxAutoUnfreezeHook.DEFAULT_FOREGROUND_RETRY_SEC).toString()
            )
        }
    }

    private fun saveAutoConfig() {
        val freezeSec = binding.etFreezeDelay.text?.toString()?.trim()?.toLongOrNull()
            ?.coerceIn(10L, 3600L) ?: IceBoxAutoUnfreezeHook.DEFAULT_FREEZE_DELAY_SEC
        val retrySec = binding.etRetryDelay.text?.toString()?.trim()?.toLongOrNull()
            ?.coerceIn(10L, 1800L) ?: IceBoxAutoUnfreezeHook.DEFAULT_FOREGROUND_RETRY_SEC
        val updates = mapOf(
            "hook.${IceBoxAutoUnfreezeHook.HOOK_ID}.enabled" to binding.swAutoRefreeze.isChecked.toString(),
            IceBoxAutoUnfreezeHook.KEY_FREEZE_DELAY_SEC to freezeSec.toString(),
            IceBoxAutoUnfreezeHook.KEY_FOREGROUND_RETRY_SEC to retrySec.toString()
        )
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = XposedConfigManager.updateEntries(requireContext(), updates)
            toast(if (ok) "已保存" else "保存失败")
        }
    }

    private fun reloadManagedApps() {
        viewLifecycleOwner.lifecycleScope.launch {
            allManagedApps = IceBoxHelper.loadManagedApps(requireContext())
            if (_binding == null) return@launch
            val frozenCount = allManagedApps.count { !it.isEnabled }
            binding.tvCount.text = "已冻结 $frozenCount / ${allManagedApps.size}"
            adapter.submitList(allManagedApps)
            binding.tvEmpty.visibility = if (allManagedApps.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun onAppClick(app: AppInfoItem) {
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

    private fun toast(msg: String) = Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
