package com.N.toolkit.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.ThemeManager
import com.N.toolkit.databinding.FragmentLogsBinding
import kotlinx.coroutines.launch

class LogsFragment : Fragment() {
    private var _binding: FragmentLogsBinding? = null
    private val binding get() = _binding!!

    private enum class LogFilter { ALL, SUCCESS, FAIL, SHELL }

    private var currentFilter = LogFilter.ALL
    private var latestLogs: List<String> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLogsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        ThemeManager.applyExpressiveTypography(binding.root)

        val filterChips = listOf(
            LogFilter.ALL to binding.chipFilterAll,
            LogFilter.SUCCESS to binding.chipFilterSuccess,
            LogFilter.FAIL to binding.chipFilterFail,
            LogFilter.SHELL to binding.chipFilterShell
        )
        filterChips.forEach { (filter, tv) ->
            SpringMotion.attachPressBounce(tv, 0.94f)
            tv.setOnClickListener {
                SpringMotion.haptic(it)
                if (currentFilter != filter) {
                    currentFilter = filter
                    updateFilterStyles(filterChips)
                    renderLogs()
                }
            }
        }
        updateFilterStyles(filterChips)

        val actionBg = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val actionFg = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurface)
        listOf(binding.btnCopyLogs, binding.btnClearLogs).forEach { btn ->
            btn.setTextColor(actionFg)
            btn.background = pillDrawable(actionBg)
            SpringMotion.attachPressBounce(btn, 0.94f)
        }

        binding.btnCopyLogs.setOnClickListener {
            SpringMotion.haptic(it)
            val filtered = filteredLogs()
            if (filtered.isEmpty()) {
                Toast.makeText(ctx, "暂无可复制日志", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("RootToolkit Logs", filtered.joinToString("\n")))
            Toast.makeText(ctx, "已复制 ${filtered.size} 条日志", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearLogs.setOnClickListener {
            SpringMotion.haptic(it)
            PrivilegeManager.clearLogs()
            Toast.makeText(ctx, "已清空日志", Toast.LENGTH_SHORT).show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            PrivilegeManager.logs.collect { list ->
                latestLogs = list
                renderLogs()
            }
        }
    }

    private fun updateFilterStyles(chips: List<Pair<LogFilter, TextView>>) {
        val ctx = requireContext()
        val selBg = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorPrimaryContainer)
        val selFg = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val defBg = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val defFg = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant)
        chips.forEach { (filter, tv) ->
            val selected = filter == currentFilter
            tv.background = pillDrawable(if (selected) selBg else defBg)
            tv.setTextColor(if (selected) selFg else defFg)
        }
    }

    private fun isFailLine(line: String): Boolean =
        line.contains("失败") || line.contains("ERR:") || line.contains("EXIT:") ||
            line.contains("异常") || line.contains("无权限") || line.contains("failed", ignoreCase = true)

    private fun isShellLine(line: String): Boolean =
        line.contains("$ ") || line.contains("exec") || line.contains("shell", ignoreCase = true) ||
            line.contains("cmd ") || line.contains("su ") || line.contains("sh ")

    private fun filteredLogs(): List<String> = when (currentFilter) {
        LogFilter.ALL -> latestLogs
        LogFilter.FAIL -> latestLogs.filter { isFailLine(it) }
        LogFilter.SHELL -> latestLogs.filter { isShellLine(it) }
        LogFilter.SUCCESS -> latestLogs.filter { !isFailLine(it) }
    }

    private fun renderLogs() {
        val ctx = context ?: return
        val list = filteredLogs()
        if (list.isEmpty()) {
            binding.emptyLogsBox.visibility = View.VISIBLE
            binding.scrollLogs.visibility = View.GONE
            return
        }
        binding.emptyLogsBox.visibility = View.GONE
        binding.scrollLogs.visibility = View.VISIBLE

        val primaryColor = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorPrimary)
        val errorColor = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorError)
        val mutedColor = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val bodyColor = ThemeManager.resolveColor(ctx, com.google.android.material.R.attr.colorOnSurface)

        val sb = SpannableStringBuilder()
        list.forEachIndexed { idx, raw ->
            if (idx > 0) sb.append('\n')
            val dotColor = if (isFailLine(raw)) errorColor else primaryColor
            val dotStart = sb.length
            sb.append("● ")
            sb.setSpan(ForegroundColorSpan(dotColor), dotStart, dotStart + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            val sep = raw.indexOf(" | ")
            if (sep > 0) {
                val tsStart = sb.length
                val ts = raw.substring(0, sep)
                sb.append(ts).append("  ")
                sb.setSpan(ForegroundColorSpan(mutedColor), tsStart, tsStart + ts.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val msgStart = sb.length
                sb.append(raw.substring(sep + 3))
                sb.setSpan(ForegroundColorSpan(bodyColor), msgStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                val msgStart = sb.length
                sb.append(raw)
                sb.setSpan(ForegroundColorSpan(bodyColor), msgStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        binding.tvLogs.text = sb
    }

    private fun pillDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 99f, resources.displayMetrics)
        setColor(color)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
