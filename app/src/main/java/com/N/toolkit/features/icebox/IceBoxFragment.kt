package com.N.toolkit.features.icebox

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentIceboxBinding
import com.N.toolkit.features.appmanager.AppInfoItem
import com.N.toolkit.ui.MainActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class IceBoxFragment : Fragment() {
    private var _binding: FragmentIceboxBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: IceBoxAdapter
    private var stateReceiverRegistered = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val pkg = intent?.getStringExtra(IceBoxStateSync.EXTRA_PACKAGE) ?: return
            val enabled = intent.getBooleanExtra(IceBoxStateSync.EXTRA_ENABLED, true)
            val updated = IceBoxHelper.applyPushedEnabledState(pkg, enabled)
            renderList(updated)
        }
    }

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
        binding.recyclerIceBox.setHasFixedSize(true)
        binding.recyclerIceBox.itemAnimator = null
        binding.recyclerIceBox.adapter = adapter

        binding.swipeRefreshIceBox.setOnRefreshListener {
            reloadManagedApps(forceRefresh = true)
        }
        binding.btnAddApp.setOnClickListener { showAddAppDialog() }
        binding.btnSettings.setOnClickListener {
            (activity as? MainActivity)?.openToolFragment(IceBoxSettingsFragment(), "冰箱设置")
        }

        // 优先使用内存缓存；仅在缓存为空且存在受管应用时自动加载，其余靠下拉刷新或添加应用时刷新
        val cached = IceBoxHelper.cachedApps
        renderList(cached)
        if (cached.isEmpty() && IceBoxHelper.getManagedPackagesLocal(requireContext()).isNotEmpty()) {
            reloadManagedApps(forceRefresh = false)
        }
        registerStateReceiver()
    }

    private fun registerStateReceiver() {
        if (stateReceiverRegistered) return
        val filter = IntentFilter(IceBoxStateSync.ACTION_PACKAGE_STATE_CHANGED)
        ContextCompat.registerReceiver(
            requireContext().applicationContext,
            stateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        stateReceiverRegistered = true
    }

    private fun unregisterStateReceiver() {
        if (!stateReceiverRegistered) return
        try {
            requireContext().applicationContext.unregisterReceiver(stateReceiver)
        } catch (_: Exception) {
        }
        stateReceiverRegistered = false
    }

    override fun onResume() {
        super.onResume()
        if (IceBoxHelper.cachedApps.isNotEmpty() && _binding != null) {
            viewLifecycleOwner.lifecycleScope.launch {
                renderList(IceBoxHelper.refreshFrozenStates(requireContext()))
            }
        }
    }

    private fun renderList(list: List<AppInfoItem>) {
        if (_binding == null) return
        adapter.submitList(list)
        binding.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun reloadManagedApps(forceRefresh: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            val apps = IceBoxHelper.loadManagedApps(requireContext(), forceRefresh = forceRefresh)
            if (_binding != null) {
                binding.swipeRefreshIceBox.isRefreshing = false
                renderList(apps)
            }
        }
    }

    private fun onAppClick(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            IceBoxHelper.unfreezeAndLaunch(requireContext(), app.packageName)
                .onSuccess { if (!app.isEnabled) renderList(IceBoxHelper.cachedApps) }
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
            if (res.success) renderList(IceBoxHelper.cachedApps) else toast("操作失败，见日志")
        }
    }

    private fun removeFromFridge(app: AppInfoItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            if (!app.isEnabled) IceBoxHelper.unfreezeApp(app.packageName)
            IceBoxHelper.removeManagedPackage(requireContext(), app.packageName)
            renderList(IceBoxHelper.cachedApps)
        }
    }

    private fun showAddAppDialog() {
        val existing = IceBoxHelper.cachedApps.map { it.packageName }.toSet()
        ToolboxKit.showAppPickerDialog(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            title = "添加应用",
            baseFilter = { it.packageName !in existing }
        ) { picked ->
            viewLifecycleOwner.lifecycleScope.launch {
                IceBoxHelper.addManagedPackage(requireContext(), picked)
                IceBoxHelper.freezeApp(picked.packageName)
                renderList(IceBoxHelper.cachedApps)
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()

    override fun onDestroyView() {
        unregisterStateReceiver()
        super.onDestroyView()
        _binding = null
    }
}
