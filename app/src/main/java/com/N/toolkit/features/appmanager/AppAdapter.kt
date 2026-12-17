package com.N.toolkit.features.appmanager

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.N.toolkit.databinding.ItemAppBinding
import com.N.toolkit.ui.SpringMotion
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

    private val iconCache = LruCache<String, Drawable>(160)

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
        val cached = iconCache.get(item.packageName)
        if (cached != null) {
            holder.b.ivIcon.setImageDrawable(cached)
        } else {
            holder.b.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            holder.iconJob = scope.launch {
                val drawable = withContext(Dispatchers.IO) { loadIconCompat(item) }
                if (drawable != null) {
                    iconCache.put(item.packageName, drawable)
                    if (holder.b.ivIcon.tag == item.packageName) {
                        holder.b.ivIcon.setImageDrawable(drawable)
                    }
                }
            }
        }

        SpringMotion.attachPressSquish(holder.b.root, 0.97f, 0.95f)
        holder.b.root.setOnClickListener { v -> SpringMotion.haptic(v); onClick(item) }
    }

    private fun loadIconCompat(item: AppInfoItem): Drawable? {
        try {
            return pm.getApplicationIcon(item.packageName)
        } catch (_: Exception) {
        }
        try {
            val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
            return pm.getApplicationInfo(item.packageName, flags).loadIcon(pm)
        } catch (_: Exception) {
        }
        if (item.sourceDir.isNotEmpty()) {
            try {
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
