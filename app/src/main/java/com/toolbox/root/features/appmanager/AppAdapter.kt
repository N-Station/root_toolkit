package com.toolbox.root.features.appmanager

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.toolbox.root.databinding.ItemAppBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppAdapter(
    private val pm: PackageManager,
    private val scope: CoroutineScope,
    private val onClick: (AppInfoItem) -> Unit
) : ListAdapter<AppInfoItem, AppAdapter.VH>(DIFF) {

    private val iconCache = LruCache<String, Drawable>(120)

    class VH(val b: ItemAppBinding) : RecyclerView.ViewHolder(b.root) {
        var iconJob: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        holder.b.tvAppName.text = item.appName
        holder.b.tvPackageName.text = "${item.packageName} · v${item.versionName} (API ${item.targetSdk})"

        val tags = buildList {
            if (item.isSystem) add("系统") else add("用户")
            if (!item.isEnabled) add("已停用")
            if (item.isSuspended) add("已冻结")
        }
        holder.b.tvStatus.text = tags.joinToString(" | ")

        holder.iconJob?.cancel()
        val cached = iconCache.get(item.packageName)
        if (cached != null) {
            holder.b.ivIcon.setImageDrawable(cached)
        } else {
            holder.b.ivIcon.setImageDrawable(null)
            holder.iconJob = scope.launch {
                val drawable = withContext(Dispatchers.IO) {
                    try {
                        pm.getApplicationIcon(item.packageName)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (drawable != null) {
                    iconCache.put(item.packageName, drawable)
                    holder.b.ivIcon.setImageDrawable(drawable)
                }
            }
        }

        holder.b.root.setOnClickListener { onClick(item) }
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
