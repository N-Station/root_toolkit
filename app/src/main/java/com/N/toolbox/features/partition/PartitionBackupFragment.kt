package com.N.toolbox.features.partition

import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.N.toolbox.R
import com.N.toolbox.core.PrivilegeManager
import com.N.toolbox.core.ToolboxKit
import com.N.toolbox.databinding.FragmentPartitionBackupBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class PartitionItem(
    val name: String,
    val byNamePath: String,
    val blockDevice: String,
    val sizeBytes: Long
)

class PartitionBackupFragment : Fragment() {
    private var _binding: FragmentPartitionBackupBinding? = null
    private val binding get() = _binding!!

    private var allPartitions: List<PartitionItem> = emptyList()
    private var query: String = ""
    private lateinit var adapter: PartitionAdapter
    private var pendingWriteTarget: PartitionItem? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val target = pendingWriteTarget ?: return@registerForActivityResult
        pendingWriteTarget = null
        if (uri != null) {
            confirmAndFlashPartition(target, uri)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPartitionBackupBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        adapter = PartitionAdapter { item -> showPartitionMenu(item) }
        binding.recyclerPartitions.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerPartitions.adapter = adapter

        binding.etSearchPartition.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        loadPartitions()
    }

    private fun loadPartitions() {
        binding.progressPartitions.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            val cmd = """
                for p in /dev/block/by-name/*; do
                  [ -e "${'$'}p" ] || continue
                  name=${'$'}(basename "${'$'}p")
                  real=${'$'}(readlink -f "${'$'}p" 2>/dev/null)
                  dev=${'$'}(basename "${'$'}real")
                  sectors=${'$'}(cat "/sys/class/block/${'$'}dev/size" 2>/dev/null || echo 0)
                  echo "${'$'}name|${'$'}p|${'$'}real|${'$'}sectors"
                done
            """.trimIndent()
            val res = ToolboxKit.execShell(cmd, log = false)
            if (!res.success) {
                ToolboxKit.logFeatureError("分区备份", res.output)
            }
            allPartitions = res.output.lines()
                .mapNotNull { line ->
                    val cols = line.trim().split("|")
                    if (cols.size < 4) return@mapNotNull null
                    val sectors = cols[3].toLongOrNull() ?: 0L
                    PartitionItem(cols[0], cols[1], cols[2], sectors * 512L)
                }
                .sortedBy { it.name.lowercase() }
            binding.progressPartitions.visibility = View.GONE
            applyFilter()
        }
    }

    private fun applyFilter() {
        val list = if (query.isEmpty()) {
            allPartitions
        } else {
            allPartitions.filter {
                it.name.lowercase().contains(query) || it.blockDevice.lowercase().contains(query)
            }
        }
        adapter.submit(list)
    }

    private fun showPartitionMenu(item: PartitionItem) {
        val sizeText = formatSize(item.sizeBytes)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("${item.name} ($sizeText)\n${item.blockDevice}")
            .setItems(arrayOf("读取备份 (.img)", "写入镜像 (.img)", "清空分区 (/dev/zero)")) { _, which ->
                when (which) {
                    0 -> backupPartition(item)
                    1 -> {
                        pendingWriteTarget = item
                        pickImageLauncher.launch(arrayOf("*/*"))
                    }
                    2 -> confirmAndWipePartition(item)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun backupPartition(item: PartitionItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            toast("正在备份 ${item.name}...")
            val outPath = "/sdcard/Download/RootToolkit/partitions/${item.name}.img"
            val cmd = "mkdir -p /sdcard/Download/RootToolkit/partitions && dd if=\"${item.byNamePath}\" of=\"$outPath\" bs=4M 2>&1"
            val res = ToolboxKit.execShell(cmd)
            if (res.success) {
                PrivilegeManager.appendLog("分区备份成功: $outPath")
                toast("已备份: Download/RootToolkit/partitions/${item.name}.img")
            } else {
                ToolboxKit.logFeatureError("分区备份(${item.name})", res.output)
                toast("备份失败，详情见日志")
            }
        }
    }

    private fun confirmAndFlashPartition(item: PartitionItem, uri: Uri) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("确认写入 ${item.name}？")
            .setMessage("将把所选镜像直接写入 ${item.byNamePath}\n(${item.blockDevice})，错误镜像可能导致设备无法启动。")
            .setPositiveButton("确认写入") { _, _ ->
                flashPartition(item, uri)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmAndWipePartition(item: PartitionItem) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("确认清空 ${item.name}？")
            .setMessage("将使用零字节彻底擦除 ${item.byNamePath}\n(${item.blockDevice})，此操作不可逆！")
            .setPositiveButton("确认清空") { _, _ ->
                wipePartition(item)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun wipePartition(item: PartitionItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            toast("正在清空 ${item.name}...")
            val countArg = if (item.sizeBytes >= 4096L) " count=${item.sizeBytes / 4096L}" else ""
            val cmd = "dd if=/dev/zero of=\"${item.byNamePath}\" bs=4096$countArg 2>&1 && sync"
            val res = ToolboxKit.execShell(cmd)
            if (res.success) {
                PrivilegeManager.appendLog("分区已清空: ${item.name}")
                toast("已清空 ${item.name}")
            } else {
                ToolboxKit.logFeatureError("清空分区(${item.name})", res.output)
                toast("清空失败，详情见日志")
            }
        }
    }

    private fun flashPartition(item: PartitionItem, uri: Uri) {
        viewLifecycleOwner.lifecycleScope.launch {
            toast("正在准备镜像并写入...")
            val tmpFile = File(requireContext().cacheDir, "flash_tmp_${item.name}.img")
            val copyOk = withContext(Dispatchers.IO) {
                runCatching {
                    requireContext().contentResolver.openInputStream(uri)?.use { input ->
                        tmpFile.outputStream().use { out -> input.copyTo(out) }
                    } ?: error("无法读取所选文件")
                }.onFailure { e ->
                    ToolboxKit.logFeatureError("分区写入(${item.name})", e.message)
                }.isSuccess
            }
            if (!copyOk) {
                toast("读取镜像失败，详情见日志")
                return@launch
            }
            val res = ToolboxKit.execShell("dd if=\"${tmpFile.absolutePath}\" of=\"${item.byNamePath}\" bs=4M 2>&1 && sync")
            tmpFile.delete()
            if (res.success) {
                PrivilegeManager.appendLog("分区写入成功: ${item.name}")
                toast("写入完成")
            } else {
                ToolboxKit.logFeatureError("分区写入(${item.name})", res.output)
                toast("写入失败，详情见日志")
            }
        }
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class PartitionAdapter(
        private val onClick: (PartitionItem) -> Unit
    ) : RecyclerView.Adapter<PartitionAdapter.VH>() {

        private var items: List<PartitionItem> = emptyList()

        fun submit(list: List<PartitionItem>) {
            items = list
            notifyDataSetChanged()
        }

        class VH(val card: MaterialCardView, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val card = MaterialCardView(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 16 }
                radius = 44f
                cardElevation = 0f
                setCardBackgroundColor(ctx.getColor(R.color.card_bg))
            }
            val box = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(36, 28, 36, 28)
            }
            val tvTitle = TextView(ctx).apply {
                textSize = 15f
                setTextColor(ctx.getColor(R.color.text_primary))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val tvSub = TextView(ctx).apply {
                textSize = 12f
                setTextColor(ctx.getColor(R.color.text_secondary))
            }
            box.addView(tvTitle)
            box.addView(tvSub)
            card.addView(box)
            return VH(card, tvTitle, tvSub)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val mb = item.sizeBytes / (1024.0 * 1024.0)
            holder.title.text = "${item.name} · ${String.format(Locale.US, "%.1f MB", mb)}"
            holder.sub.text = item.blockDevice
            holder.card.setOnClickListener { onClick(item) }
        }

        override fun getItemCount() = items.size
    }
}
