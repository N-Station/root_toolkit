package com.N.toolkit.features.icebox

import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolkit.R
import com.N.toolkit.databinding.FragmentIceboxSettingsBinding
import com.N.toolkit.ui.MainActivity
import com.N.toolkit.ui.SpringMotion
import com.N.toolkit.xposed.XposedConfigManager
import com.N.toolkit.xposed.hooks.IceBoxAutoUnfreezeHook
import kotlinx.coroutines.launch

class IceBoxSettingsFragment : Fragment() {
    private var _binding: FragmentIceboxSettingsBinding? = null
    private val binding get() = _binding!!
    private var suppressSwitch = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentIceboxSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        updateCount()
        binding.btnFreezeAll.setOnClickListener { v ->
            SpringMotion.haptic(v)
            freezeAllRunning()
        }
        binding.btnSave.setOnClickListener { v ->
            SpringMotion.haptic(v)
            saveConfig()
        }
        binding.btnPinShortcut.setOnClickListener { v ->
            SpringMotion.haptic(v)
            pinDesktopShortcut()
        }
        binding.swAutoUnfreeze.setOnCheckedChangeListener { _, _ ->
            if (!suppressSwitch) saveConfig()
        }
        binding.swAutoRefreeze.setOnCheckedChangeListener { _, _ ->
            if (!suppressSwitch) saveConfig()
        }
        loadConfig()
    }

    private fun pinDesktopShortcut() {
        val ctx = requireContext()
        val sm = ctx.getSystemService(ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            toast("桌面不支持快捷方式")
            return
        }
        val launchIntent = Intent(ctx, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(MainActivity.EXTRA_OPEN_TOOL, "icebox")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val shortcut = ShortcutInfo.Builder(ctx, "shortcut_icebox")
            .setShortLabel("冰箱")
            .setLongLabel("冰箱")
            .setIcon(Icon.createWithResource(ctx, R.mipmap.ic_launcher))
            .setIntent(launchIntent)
            .build()
        val requested = sm.requestPinShortcut(shortcut, null)
        toast(if (requested) "已请求添加到桌面" else "添加失败")
    }

    private fun updateCount() {
        if (_binding == null) return
        val apps = IceBoxHelper.cachedApps
        val frozenCount = apps.count { !it.isEnabled }
        binding.tvCount.text = "已冻结 $frozenCount / ${apps.size}"
    }

    private fun loadConfig() {
        viewLifecycleOwner.lifecycleScope.launch {
            val snap = XposedConfigManager.loadConfig(requireContext())
            if (_binding == null) return@launch
            suppressSwitch = true
            binding.swAutoUnfreeze.isChecked = snap.getBoolean(
                IceBoxAutoUnfreezeHook.KEY_AUTO_UNFREEZE_ENABLED,
                IceBoxAutoUnfreezeHook.DEFAULT_AUTO_UNFREEZE_ENABLED
            )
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

    private fun saveConfig() {
        val freezeSec = binding.etFreezeDelay.text?.toString()?.trim()?.toLongOrNull()
            ?.coerceIn(IceBoxAutoUnfreezeHook.MIN_DELAY_SEC, 3600L) ?: IceBoxAutoUnfreezeHook.DEFAULT_FREEZE_DELAY_SEC
        val retrySec = binding.etRetryDelay.text?.toString()?.trim()?.toLongOrNull()
            ?.coerceIn(IceBoxAutoUnfreezeHook.MIN_DELAY_SEC, 1800L) ?: IceBoxAutoUnfreezeHook.DEFAULT_FOREGROUND_RETRY_SEC
        val updates = mapOf(
            IceBoxAutoUnfreezeHook.KEY_AUTO_UNFREEZE_ENABLED to binding.swAutoUnfreeze.isChecked.toString(),
            "hook.${IceBoxAutoUnfreezeHook.HOOK_ID}.enabled" to binding.swAutoRefreeze.isChecked.toString(),
            IceBoxAutoUnfreezeHook.KEY_FREEZE_DELAY_SEC to freezeSec.toString(),
            IceBoxAutoUnfreezeHook.KEY_FOREGROUND_RETRY_SEC to retrySec.toString()
        )
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = XposedConfigManager.updateEntries(requireContext(), updates)
            toast(if (ok) "已保存" else "保存失败")
        }
    }

    private fun freezeAllRunning() {
        viewLifecycleOwner.lifecycleScope.launch {
            val apps = if (IceBoxHelper.cachedApps.isNotEmpty()) {
                IceBoxHelper.cachedApps
            } else {
                IceBoxHelper.loadManagedApps(requireContext())
            }
            val count = IceBoxHelper.freezeAllRunning(apps)
            updateCount()
            toast(if (count > 0) "已冻结 $count 个应用" else "无待冻结应用")
        }
    }

    private fun toast(msg: String) = Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
