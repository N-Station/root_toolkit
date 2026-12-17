package com.N.toolkit.features.appmanager

import android.content.pm.PackageManager
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.N.toolkit.core.AppIconLoader
import com.N.toolkit.databinding.ItemAppBinding
import com.N.toolkit.ui.SpringMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppAdapter(
    @Suppress("UNUSED_PARAMETER") private val pm: PackageManager,
    private val scope: CoroutineScope,
    private val onClick: (AppInfoItem) -> Unit
) : ListAdapter<AppInfoItem, AppAdapter.VH>(DIFF) {

    class VH(val b: ItemAppBinding) : RecyclerView.ViewHolder(b.root) {
        var iconJob: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        holder.b.tvAppName.text = item.appName
        holder.b.tvPackageName.text = if (item.versionName.isNotBlank()) "${item.packageName} · v${item.versionName}" else item.packageName

        val tags = buildList {
            if (item.isSystem) add("系统") else add("用户")
            if (!item.isEnabled) add("已停用")
            if (item.isSuspended) add("已冻结")
        }
        holder.b.tvStatus.text = tags.joinToString(" | ")

        holder.iconJob?.cancel()
        holder.b.ivIcon.tag = item.packageName
        val cached = AppIconLoader.getCached(item.packageName)
        if (cached != null) {
            holder.b.ivIcon.setImageDrawable(cached)
        } else {
            holder.b.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            val appCtx = holder.b.root.context.applicationContext
            holder.iconJob = scope.launch {
                val drawable = withContext(Dispatchers.IO) {
                    AppIconLoader.load(appCtx, item.packageName, item.sourceDir)
                }
                if (drawable != null && holder.b.ivIcon.tag == item.packageName) {
                    holder.b.ivIcon.setImageDrawable(drawable)
                }
            }
        }

        SpringMotion.attachPressSquish(holder.b.root, 0.97f, 0.95f)
        holder.b.root.setOnClickListener { v -> SpringMotion.haptic(v); onClick(item) }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<AppInfoItem>() {
            override fun areItemsTheSame(oldItem: AppInfoItem, newItem: AppInfoItem) =
                oldItem.packageName == newItem.packageName

            override fun areContentsTheSame(oldItem: AppInfoItem, newItem: AppInfoItem) =
                oldItem == newItem
        }
    }
}
