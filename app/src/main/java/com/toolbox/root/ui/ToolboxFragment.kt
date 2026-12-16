package com.toolbox.root.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.toolbox.root.core.PrivilegeManager
import com.toolbox.root.core.ToolMenuItem
import com.toolbox.root.core.ToolMenuRegistry
import com.toolbox.root.databinding.FragmentToolboxBinding
import com.toolbox.root.databinding.ItemToolMenuBinding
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
        val adapter = MenuAdapter(ToolMenuRegistry.items) { item ->
            (activity as? MainActivity)?.openToolFragment(item.creator())
        }
        binding.recyclerMenu.layoutManager = LinearLayoutManager(requireContext())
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
    ) : RecyclerView.Adapter<MenuAdapter.VH>() {

        private var currentLevel: Int = 0

        fun updatePrivilegeLevel(level: Int) {
            currentLevel = level
            notifyDataSetChanged()
        }

        class VH(val b: ItemToolMenuBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(ItemToolMenuBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val available = currentLevel >= item.requiredMode.level
            holder.b.tvTitle.text = item.title
            holder.b.tvSubtitle.text = item.subtitle
            holder.b.root.alpha = if (available) 1.0f else 0.45f
            holder.b.root.isEnabled = available
            holder.b.root.isClickable = available
            holder.b.root.setOnClickListener(if (available) {
                View.OnClickListener { onClick(item) }
            } else {
                null
            })
        }

        override fun getItemCount() = items.size
    }
}
