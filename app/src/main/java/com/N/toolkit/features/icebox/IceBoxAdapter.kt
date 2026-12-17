package com.N.toolkit.features.icebox

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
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

    private val iconCache = LruCache<String, Drawable>(64)

    class VH(val b: ItemIceboxAppBinding) : RecyclerView.ViewHolder(b.root) {
        var iconJob: Job? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemIceboxAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        holder.b.tvAppName.text = item.appName
        holder.b.ivIcon.alpha = if (item.isEnabled) 1.0f else 0.48f

        holder.iconJob?.cancel()
        holder.b.ivIcon.tag = item.packageName
        val cached = iconCache.get(item.packageName)
        if (cached != null) {
            holder.b.ivIcon.setImageDrawable(cached)
        } else {
            holder.b.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            holder.iconJob = scope.launch {
                val drawable = withContext(Dispatchers.IO) { loadRealIcon(item) }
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

    private fun loadRealIcon(item: AppInfoItem): Drawable? {
        val pm = context.packageManager
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
        try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(item.packageName, PackageManager.ApplicationInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(item.packageName, flags)
            }
            return info.loadIcon(pm)
        } catch (_: Exception) {
        }
        if (item.sourceDir.isNotEmpty()) {
            try {
                @Suppress("DEPRECATION")
                val pkgInfo = pm.getPackageArchiveInfo(item.sourceDir, 0)
                val appInfo = pkgInfo?.applicationInfo
                if (appInfo != null) {
                    appInfo.sourceDir = item.sourceDir
                    appInfo.publicSourceDir = item.sourceDir
                    return appInfo.loadIcon(pm)
                }
            } catch (_: Exception) {
            }
        }
        return null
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
