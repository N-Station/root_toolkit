package com.N.toolkit.features.icebox

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.N.toolkit.databinding.ItemIceboxAppBinding
import com.N.toolkit.features.appmanager.AppInfoItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class IceBoxAdapter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onClick: (AppInfoItem) -> Unit,
    private val onLongClick: (AppInfoItem) -> Unit
) : ListAdapter<AppInfoItem, IceBoxAdapter.VH>(DIFF) {

    private val iconCache = LruCache<String, Drawable>(160)

    class VH(val b: ItemIceboxAppBinding) : RecyclerView.ViewHolder(b.root) {
        var iconJob: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        return VH(ItemIceboxAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        holder.b.tvAppName.text = item.appName
        holder.b.tvPackageName.text = if (item.isSystem) "${item.packageName} · 系统" else item.packageName
        holder.b.tvStatus.text = if (item.isEnabled) {
            "运行中 · 点击直接打开"
        } else {
            "已冻结 · 点击解冻并打开"
        }
        holder.b.ivIcon.alpha = if (item.isEnabled) 1.0f else 0.52f

        holder.iconJob?.cancel()
        holder.b.ivIcon.tag = item.packageName
        val cached = iconCache.get(item.packageName)
        if (cached != null) {
            holder.b.ivIcon.setImageDrawable(cached)
        } else {
            holder.b.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            holder.iconJob = scope.launch {
                val drawable = withContext(Dispatchers.IO) { runCatching { context.packageManager.getApplicationIcon(item.packageName) }.getOrNull() }
                if (drawable != null) {
                    iconCache.put(item.packageName, drawable)
                    if (holder.b.ivIcon.tag == item.packageName) {
                        holder.b.ivIcon.setImageDrawable(drawable)
                    }
                }
            }
        }

        holder.b.root.setOnClickListener { onClick(item) }
        holder.b.root.setOnLongClickListener {
            onLongClick(item)
            true
        }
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
