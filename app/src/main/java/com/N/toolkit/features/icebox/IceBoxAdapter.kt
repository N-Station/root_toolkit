package com.N.toolkit.features.icebox

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.N.toolkit.core.AppIconLoader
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
        val cached = AppIconLoader.getCached(item.packageName)
        if (cached != null) {
            holder.b.ivIcon.setImageDrawable(cached)
        } else {
            holder.b.ivIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            holder.iconJob = scope.launch {
                val drawable = withContext(Dispatchers.IO) {
                    AppIconLoader.load(context.applicationContext, item.packageName, item.sourceDir)
                }
                if (drawable != null && holder.b.ivIcon.tag == item.packageName) {
                    holder.b.ivIcon.setImageDrawable(drawable)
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
