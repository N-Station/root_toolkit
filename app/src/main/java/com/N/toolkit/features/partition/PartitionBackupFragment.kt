package com.N.toolkit.features.partition

import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.N.toolkit.R
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.ToolboxKit
import com.N.toolkit.databinding.FragmentPartitionBackupBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PartitionItem(
    val name: String,
    val byNamePath: String,
    val blockDevice: String,
    val sizeBytes: Long,
    val startSector512: Long = 0L,
    val sizeSectors512: Long = 0L,
    val sectorSizeBytes: Int = 4096,
    val lun: Int = 0
) {
    val startSector: Long
        get() = if (sectorSizeBytes > 0) (startSector512 * 512L) / sectorSizeBytes else startSector512
    val numPartitionSectors: Long
        get() = if (sectorSizeBytes > 0) (sizeSectors512 * 512L) / sectorSizeBytes else sizeSectors512
    val startByte: Long
        get() = startSector512 * 512L
}

class PartitionBackupFragment : Fragment() {
    companion object {
        @Volatile
        private var cachedPartitions: List<PartitionItem> = emptyList()
    }
    private var _binding: FragmentPartitionBackupBinding? = null
    private val binding get() = _binding!!

    private var allPartitions: List<PartitionItem> = emptyList()
    private var filteredPartitions: List<PartitionItem> = emptyList()
    private var query: String = ""
    private var batchMode: Boolean = false
    private val selectedNames = linkedSetOf<String>()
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
        adapter = PartitionAdapter(
            onClick = { item ->
                if (batchMode) {
                    toggleSelection(item)
                } else {
                    showPartitionMenu(item)
                }
            },
            onLongClick = { item ->
                if (!batchMode) {
                    setBatchMode(true)
                }
                toggleSelection(item)
            }
        )
        binding.recyclerPartitions.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerPartitions.adapter = adapter

        binding.btnToggleBatch.setOnClickListener {
            setBatchMode(!batchMode)
        }
        binding.btnSelectAll.setOnClickListener {
            filteredPartitions.forEach { selectedNames.add(it.name) }
            updateBatchUi()
        }
        binding.btnClearSelection.setOnClickListener {
            selectedNames.clear()
            updateBatchUi()
        }
        binding.btnExportBatch.setOnClickListener {
            val targets = allPartitions.filter { selectedNames.contains(it.name) }
            if (targets.isEmpty()) {
                toast("请先选择分区")
                return@setOnClickListener
            }
            confirmBatchBackup(targets)
        }

        binding.etSearchPartition.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        updateBatchUi()
        binding.swipeRefreshPartitions.setOnRefreshListener {
            loadPartitions(forceRefresh = true)
        }
        loadPartitions(forceRefresh = false)
    }

    private fun setBatchMode(enabled: Boolean) {
        batchMode = enabled
        if (!enabled) {
            selectedNames.clear()
        }
        updateBatchUi()
    }

    private fun toggleSelection(item: PartitionItem) {
        if (!selectedNames.add(item.name)) {
            selectedNames.remove(item.name)
        }
        updateBatchUi()
    }

    private fun updateBatchUi() {
        binding.btnToggleBatch.text = if (batchMode) "退出批量" else "批量备份"
        val vis = if (batchMode) View.VISIBLE else View.GONE
        binding.btnSelectAll.visibility = vis
        binding.btnClearSelection.visibility = vis
        binding.btnExportBatch.visibility = vis
        binding.btnExportBatch.text = "导出 UFS (${selectedNames.size})"
        binding.btnExportBatch.isEnabled = selectedNames.isNotEmpty()
        adapter.updateBatchState(batchMode, selectedNames.toSet())
    }

    private fun loadPartitions(forceRefresh: Boolean = false) {
        if (!forceRefresh && cachedPartitions.isNotEmpty()) {
            allPartitions = cachedPartitions
            binding.progressPartitions.visibility = View.GONE
            binding.swipeRefreshPartitions.isRefreshing = false
            applyFilter()
            return
        }
        if (!binding.swipeRefreshPartitions.isRefreshing) {
            binding.progressPartitions.visibility = View.VISIBLE
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val cmd = """
                for p in /dev/block/by-name/*; do
                  [ -e "${'$'}p" ] || continue
                  name="${'$'}{p##*/}"
                  real="${'$'}(readlink -f "${'$'}p" 2>/dev/null)" || continue
                  dev="${'$'}{real##*/}"
                  size512=0; [ -r "/sys/class/block/${'$'}dev/size" ] && read -r size512 < "/sys/class/block/${'$'}dev/size"
                  start512=0; [ -r "/sys/class/block/${'$'}dev/start" ] && read -r start512 < "/sys/class/block/${'$'}dev/start"
                  disk="${'$'}dev"
                  while :; do
                    case "${'$'}disk" in
                      *[0-9]) disk="${'$'}{disk%?}" ;;
                      *) break ;;
                    esac
                  done
                  case "${'$'}disk" in
                    mmcblk*p|nvme*n*p) disk="${'$'}{disk%p}" ;;
                  esac
                  secSize=0; [ -r "/sys/block/${'$'}disk/queue/logical_block_size" ] && read -r secSize < "/sys/block/${'$'}disk/queue/logical_block_size"
                  echo "${'$'}name|${'$'}p|${'$'}real|${'$'}size512|${'$'}start512|${'$'}secSize|${'$'}disk"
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
                    val size512 = cols[3].toLongOrNull() ?: 0L
                    val start512 = cols.getOrNull(4)?.toLongOrNull() ?: 0L
                    val disk = cols.getOrNull(6).orEmpty()
                    val rawSecSize = cols.getOrNull(5)?.toIntOrNull() ?: 0
                    val sectorSize = when {
                        rawSecSize == 512 || rawSecSize == 4096 -> rawSecSize
                        disk.startsWith("sd") -> 4096
                        else -> 512
                    }
                    val lun = if (disk.startsWith("sd") && disk.length == 3 && disk[2] in 'a'..'z') {
                        disk[2] - 'a'
                    } else {
                        0
                    }
                    PartitionItem(
                        name = cols[0],
                        byNamePath = cols[1],
                        blockDevice = cols[2],
                        sizeBytes = size512 * 512L,
                        startSector512 = start512,
                        sizeSectors512 = size512,
                        sectorSizeBytes = sectorSize,
                        lun = lun
                    )
                }
                .sortedBy { it.name.lowercase() }
            cachedPartitions = allPartitions
            binding.progressPartitions.visibility = View.GONE
            binding.swipeRefreshPartitions.isRefreshing = false
            applyFilter()
        }
    }

    private fun applyFilter() {
        filteredPartitions = if (query.isEmpty()) {
            allPartitions
        } else {
            allPartitions.filter {
                it.name.lowercase().contains(query) || it.blockDevice.lowercase().contains(query)
            }
        }
        adapter.submit(filteredPartitions)
    }

    private fun showPartitionMenu(item: PartitionItem) {
        val sizeText = formatSize(item.sizeBytes)
        com.N.toolkit.ui.Md3BottomSheet.showActionSheet(
            context = requireContext(),
            title = "${item.name} · $sizeText",
            subtitle = "LUN${item.lun} · ${item.blockDevice}",
            headerIconRes = null,
            actions = listOf(
                com.N.toolkit.ui.Md3BottomSheet.ActionItem("读取备份 (.img)", null) {
                    backupPartition(item)
                },
                com.N.toolkit.ui.Md3BottomSheet.ActionItem("写入镜像 (.img)", null) {
                    pendingWriteTarget = item
                    pickImageLauncher.launch(arrayOf("*/*"))
                },
                com.N.toolkit.ui.Md3BottomSheet.ActionItem("清空分区 (/dev/zero)", null, isDanger = true) {
                    confirmAndWipePartition(item)
                }
            )
        )
    }

    private fun confirmBatchBackup(targets: List<PartitionItem>) {
        val totalBytes = targets.sumOf { it.sizeBytes }
        val luns = targets.map { it.lun }.distinct().sorted().joinToString(", ")
        com.N.toolkit.ui.Md3BottomSheet.showActionSheet(
            context = requireContext(),
            title = "批量导出 UFS (${targets.size})",
            subtitle = "约 ${formatSize(totalBytes)} · LUN: $luns · Download/RootToolkit/partitions/",
            headerIconRes = null,
            actions = listOf(
                com.N.toolkit.ui.Md3BottomSheet.ActionItem("开始导出 .img / XML", null) {
                    batchBackupPartitions(targets)
                }
            )
        )
    }

    private fun batchBackupPartitions(targets: List<PartitionItem>) {
        binding.btnExportBatch.isEnabled = false
        binding.progressPartitions.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val relDir = "Download/RootToolkit/partitions/ufs_backup_$stamp"
            val outDir = "/sdcard/$relDir"
            val mkdirRes = ToolboxKit.execShell("mkdir -p \"$outDir\"", log = false)
            if (!mkdirRes.success) {
                ToolboxKit.logFeatureError("批量分区备份", mkdirRes.output)
                toast("创建导出目录失败，详情见日志")
                binding.progressPartitions.visibility = View.GONE
                updateBatchUi()
                return@launch
            }

            val exported = mutableListOf<PartitionItem>()
            var failCount = 0
            targets.forEachIndexed { idx, item ->
                val imgPath = "$outDir/${item.name}.img"
                val cmd = "dd if=\"${item.byNamePath}\" of=\"$imgPath\" bs=4M 2>&1"
                val res = ToolboxKit.execShell(cmd, log = false)
                if (res.success) {
                    exported.add(item)
                    PrivilegeManager.appendLog("批量备份 (${idx + 1}/${targets.size}): ${item.name}.img")
                } else {
                    failCount++
                    ToolboxKit.logFeatureError("批量备份(${item.name})", res.output)
                }
            }

            if (exported.isNotEmpty()) {
                val byLun = exported.groupBy { it.lun }.toSortedMap()
                val tmpDir = File(requireContext().cacheDir, "ufs_xml_$stamp").apply { mkdirs() }
                try {
                    val xmlWriteCommands = mutableListOf<String>()
                    byLun.forEach { (lun, list) ->
                        val xmlName = "rawprogram$lun.xml"
                        val xmlContent = buildRawProgramXml(list.sortedBy { it.startSector })
                        val localXml = File(tmpDir, xmlName)
                        localXml.writeText(xmlContent, Charsets.UTF_8)
                        xmlWriteCommands.add("cp \"${localXml.absolutePath}\" \"$outDir/$xmlName\"")
                    }
                    val manifestXml = buildManifestXml(exported.sortedWith(compareBy({ it.lun }, { it.startSector })))
                    val localManifest = File(tmpDir, "partitions_manifest.xml")
                    localManifest.writeText(manifestXml, Charsets.UTF_8)
                    xmlWriteCommands.add("cp \"${localManifest.absolutePath}\" \"$outDir/partitions_manifest.xml\"")
                    xmlWriteCommands.add("sync")

                    val cpRes = ToolboxKit.execShell(xmlWriteCommands.joinToString(" && "), log = false)
                    if (!cpRes.success) {
                        ToolboxKit.logFeatureError("生成UFS XML描述", cpRes.output)
                    }
                } finally {
                    tmpDir.deleteRecursively()
                }
            }

            binding.progressPartitions.visibility = View.GONE
            if (exported.isNotEmpty()) {
                val summary = if (failCount > 0) {
                    "已导出 ${exported.size} 个（失败 $failCount）：$relDir"
                } else {
                    "已导出 ${exported.size} 个分区及 XML：$relDir"
                }
                PrivilegeManager.appendLog(summary)
                toast(summary)
                setBatchMode(false)
            } else {
                toast("导出全部失败，详情见日志")
                updateBatchUi()
            }
        }
    }

    private fun buildRawProgramXml(partitions: List<PartitionItem>): String {
        val sb = StringBuilder()
        sb.appendLine("<?xml version=\"1.0\" ?>")
        sb.appendLine("<data>")
        partitions.forEach { p ->
            val sizeKb = String.format(Locale.US, "%.1f", p.sizeBytes / 1024.0)
            val startHex = "0x" + p.startByte.toString(16)
            val label = xmlEscape(p.name)
            sb.appendLine(
                "  <program SECTOR_SIZE_IN_BYTES=\"${p.sectorSizeBytes}\" " +
                    "file_sector_offset=\"0\" " +
                    "filename=\"$label.img\" " +
                    "label=\"$label\" " +
                    "num_partition_sectors=\"${p.numPartitionSectors}\" " +
                    "physical_partition_number=\"${p.lun}\" " +
                    "size_in_KB=\"$sizeKb\" " +
                    "sparse=\"false\" " +
                    "start_byte_hex=\"$startHex\" " +
                    "start_sector=\"${p.startSector}\" />"
            )
        }
        sb.appendLine("</data>")
        return sb.toString()
    }

    private fun buildManifestXml(partitions: List<PartitionItem>): String {
        val createdAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date())
        val sb = StringBuilder()
        sb.appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        sb.appendLine("<ufs_backup generator=\"RootToolkit\" created_at=\"$createdAt\" count=\"${partitions.size}\">")
        partitions.forEach { p ->
            val name = xmlEscape(p.name)
            val dev = xmlEscape(p.blockDevice)
            sb.appendLine(
                "  <partition label=\"$name\" filename=\"$name.img\" lun=\"${p.lun}\" " +
                    "sector_size=\"${p.sectorSizeBytes}\" start_sector=\"${p.startSector}\" " +
                    "num_sectors=\"${p.numPartitionSectors}\" size_bytes=\"${p.sizeBytes}\" " +
                    "device=\"$dev\" rawprogram=\"rawprogram${p.lun}.xml\" />"
            )
        }
        sb.appendLine("</ufs_backup>")
        return sb.toString()
    }

    private fun xmlEscape(value: String): String =
        value.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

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
        private val onClick: (PartitionItem) -> Unit,
        private val onLongClick: (PartitionItem) -> Unit
    ) : RecyclerView.Adapter<PartitionAdapter.VH>() {

        private var items: List<PartitionItem> = emptyList()
        private var batchMode: Boolean = false
        private var selected: Set<String> = emptySet()

        fun submit(list: List<PartitionItem>) {
            items = list
            notifyDataSetChanged()
        }

        fun updateBatchState(batch: Boolean, selectedSet: Set<String>) {
            batchMode = batch
            selected = selectedSet
            notifyDataSetChanged()
        }

        class VH(
            val card: MaterialCardView,
            val check: MaterialCheckBox,
            val title: TextView,
            val sub: TextView
        ) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val dp = ctx.resources.displayMetrics.density
            val surfaceLow = com.N.toolkit.core.ThemeManager.resolveColor(
                ctx,
                com.google.android.material.R.attr.colorSurfaceContainerLow
            )
            val onSurface = com.N.toolkit.core.ThemeManager.resolveColor(
                ctx,
                com.google.android.material.R.attr.colorOnSurface
            )
            val onSurfaceVar = com.N.toolkit.core.ThemeManager.resolveColor(
                ctx,
                com.google.android.material.R.attr.colorOnSurfaceVariant
            )
            val card = MaterialCardView(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
                radius = 24f * dp
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(surfaceLow)
            }
            com.N.toolkit.ui.SpringMotion.attachPressSquish(card, 0.98f, 0.96f)
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val hPad = (18 * dp).toInt()
                val vPad = (14 * dp).toInt()
                setPadding(hPad, vPad, hPad, vPad)
            }
            val check = MaterialCheckBox(ctx).apply {
                isClickable = false
                isFocusable = false
                visibility = View.GONE
            }
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (4 * dp).toInt()
                }
            }
            val tvTitle = TextView(ctx).apply {
                textSize = 15f
                setTextColor(onSurface)
                setTypeface(null, android.graphics.Typeface.BOLD)
                com.N.toolkit.core.ThemeManager.styleTextView(this, tabularNumbers = true)
            }
            val tvSub = TextView(ctx).apply {
                textSize = 12f
                setTextColor(onSurfaceVar)
                com.N.toolkit.core.ThemeManager.styleTextView(this, tabularNumbers = true)
            }
            box.addView(tvTitle)
            box.addView(tvSub)
            row.addView(check)
            row.addView(box)
            card.addView(row)
            return VH(card, check, tvTitle, tvSub)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val mb = item.sizeBytes / (1024.0 * 1024.0)
            holder.title.text = "${item.name} · ${String.format(Locale.US, "%.1f MB", mb)}"
            holder.sub.text = "LUN${item.lun} · ${item.blockDevice}"
            holder.check.visibility = if (batchMode) View.VISIBLE else View.GONE
            holder.check.isChecked = selected.contains(item.name)
            holder.card.setOnClickListener { onClick(item) }
            holder.card.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }

        override fun getItemCount() = items.size
    }
}
