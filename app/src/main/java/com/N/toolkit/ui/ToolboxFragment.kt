package com.N.toolkit.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.N.toolkit.R
import com.N.toolkit.core.PrivilegeManager
import com.N.toolkit.core.ThemeManager
import com.N.toolkit.core.ToolMenuItem
import com.N.toolkit.core.ToolMenuRegistry
import com.N.toolkit.databinding.FragmentToolboxBinding
import com.N.toolkit.databinding.ItemToolMenuBinding
import kotlinx.coroutines.launch

class ToolboxFragment : Fragment() {
    private var _binding: FragmentToolboxBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentToolboxBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val rows = buildList {
            var lastGroup = ""
            ToolMenuRegistry.items.forEach { item ->
                if (item.group != lastGroup) {
                    lastGroup = item.group
                    add(Row.Section(lastGroup))
                }
                add(Row.Tile(item))
            }
        }

        val adapter = MenuAdapter(rows) { item ->
            (activity as? MainActivity)?.openToolFragment(item.creator(), item.title)
        }
        val lm = GridLayoutManager(requireContext(), 2).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    if (rows[position] is Row.Section) 2 else 1
            }
        }
        binding.recyclerMenu.layoutManager = lm
        binding.recyclerMenu.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            PrivilegeManager.state.collect { state ->
                adapter.updatePrivilegeLevel(state.mode.level)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private sealed interface Row {
        data class Section(val title: String) : Row
        data class Tile(val item: ToolMenuItem) : Row
    }

    private class MenuAdapter(
        private val rows: List<Row>,
        private val onClick: (ToolMenuItem) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var currentLevel: Int = -1

        fun updatePrivilegeLevel(level: Int) {
            if (currentLevel == level) return
            currentLevel = level
            notifyDataSetChanged()
        }

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Row.Section) TYPE_SECTION else TYPE_TILE

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_SECTION) {
                SectionVH(inflater.inflate(R.layout.item_tool_section, parent, false) as TextView)
            } else {
                TileVH(ItemToolMenuBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Section -> (holder as SectionVH).tv.text = row.title
                is Row.Tile -> {
                    val h = holder as TileVH
                    val item = row.item
                    val available = currentLevel >= item.requiredMode.level
                    h.b.ivIcon.setImageResource(item.iconRes)
                    h.b.tvTitle.text = item.title
                    h.b.tvSubtitle.text = item.subtitle
                    h.b.root.alpha = if (available) 1.0f else 0.45f
                    h.b.root.isEnabled = available
                    h.b.root.isClickable = available
                    h.b.root.setOnClickListener(if (available) {
                        View.OnClickListener { v ->
                            SpringMotion.haptic(v)
                            onClick(item)
                        }
                    } else {
                        null
                    })
                }
            }
        }

        override fun getItemCount() = rows.size

        private class SectionVH(val tv: TextView) : RecyclerView.ViewHolder(tv) {
            init {
                ThemeManager.styleTextView(tv)
            }
        }

        private class TileVH(val b: ItemToolMenuBinding) : RecyclerView.ViewHolder(b.root) {
            init {
                ThemeManager.styleTextView(b.tvTitle)
                ThemeManager.styleTextView(b.tvSubtitle)
                SpringMotion.attachPressBounce(b.root, 0.96f)
            }
        }

        companion object {
            private const val TYPE_SECTION = 0
            private const val TYPE_TILE = 1
        }
    }
}
