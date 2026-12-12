package au.nastv.app

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import au.nastv.app.databinding.PlayOnRowBinding

internal class OutputAdapter(
    private val onClick: (Output) -> Unit,
    private val color: (Int) -> Int,
) : ListAdapter<Output, OutputAdapter.Holder>(DIFF) {

    var active: String = ""

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = PlayOnRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        holder.binding.outName.text = item.name
        holder.binding.outStatus.text = item.status
        val on = item.id == active
        holder.binding.root.setBackgroundColor(if (on) color(R.color.accent_dim) else Color.TRANSPARENT)
        holder.binding.root.alpha = when {
            item.disabled -> 0.55f
            item.stale -> 0.45f
            else -> 1f
        }
        holder.binding.outName.setTextColor(color(if (on) R.color.accent else R.color.fg))
        holder.binding.root.setOnClickListener { onClick(item) }
    }

    class Holder(val binding: PlayOnRowBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(items: List<Output>, activeId: String) {
        active = activeId
        submitList(items.toList())
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Output>() {
            override fun areItemsTheSame(a: Output, b: Output) = a.id == b.id
            override fun areContentsTheSame(a: Output, b: Output) = a == b
        }
    }
}
