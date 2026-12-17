package com.N.toolkit.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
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

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentToolboxBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val adapter = MenuAdapter(ToolMenuRegistry.items) { item ->
            (activity as? MainActivity)?.openToolFragment(item.creator(), item.title)
        }
        binding.recyclerMenu.layoutManager = GridLayoutManager(requireContext(), 2)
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

    private class MenuAdapter(
        private val items: List<ToolMenuItem>,
        private val onClick: (ToolMenuItem) -> Unit
    ) : RecyclerView.Adapter<MenuAdapter.TileVH>() {

        private var currentLevel: Int = -1

        fun updatePrivilegeLevel(level: Int) {
            if (currentLevel == level) return
            currentLevel = level
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            TileVH(ItemToolMenuBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: TileVH, position: Int) {
            val item = items[position]
            val available = currentLevel >= item.requiredMode.level
            holder.b.tvTitle.text = item.title
            holder.b.tvSubtitle.text = item.subtitle
            holder.b.root.alpha = if (available) 1.0f else 0.45f
            holder.b.root.isEnabled = available
            holder.b.root.isClickable = available
            holder.b.root.setOnClickListener(if (available) {
                View.OnClickListener { v ->
                    SpringMotion.haptic(v)
                    onClick(item)
                }
            } else null)
        }

        override fun getItemCount() = items.size

        class TileVH(val b: ItemToolMenuBinding) : RecyclerView.ViewHolder(b.root) {
            init {
                ThemeManager.styleTextView(b.tvTitle)
                ThemeManager.styleTextView(b.tvSubtitle)
                SpringMotion.attachPressBounce(b.root, 0.96f)
            }
        }
    }
}
