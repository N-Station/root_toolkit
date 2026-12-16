package com.toolbox.root.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.toolbox.root.core.ToolMenuItem
import com.toolbox.root.core.ToolMenuRegistry
import com.toolbox.root.databinding.FragmentToolboxBinding
import com.toolbox.root.databinding.ItemToolMenuBinding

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
        binding.recyclerMenu.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerMenu.adapter = MenuAdapter(ToolMenuRegistry.items) { item ->
            (activity as? MainActivity)?.openToolFragment(item.creator())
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

        class VH(val b: ItemToolMenuBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(ItemToolMenuBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvTitle.text = item.title
            holder.b.tvSubtitle.text = item.subtitle
            holder.b.tvRequire.text = "最低需求: ${item.requiredMode.label}"
            holder.b.root.setOnClickListener { onClick(item) }
        }

        override fun getItemCount() = items.size
    }
}
