package au.nastv.app

import android.graphics.Outline
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import au.nastv.app.databinding.RowBinding

internal class BrowseAdapter(
    private val onClick: (Row) -> Unit,
    private val onLong: (Row) -> Boolean,
    private val bindThumb: (ImageView, Row) -> Unit,
) : ListAdapter<Row, BrowseAdapter.Holder>(DIFF) {

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
        val binding = RowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        round(binding.thumb)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position)
        holder.row = row
        val title = if (row is Row.Dir) "▸  " + row.title else row.title
        holder.binding.title.text = title
        val detail = when (row) {
            is Row.Dir -> row.badge
            is Row.Dlna -> listOf(row.badge, row.extra.ifEmpty { Format.size(row.entry.size) })
                .filter { it.isNotEmpty() }.joinToString(" · ")
            is Row.File -> listOf(row.badge, Format.fileMeta(row.item)).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        if (detail.isEmpty()) {
            holder.binding.meta.visibility = View.GONE
        } else {
            holder.binding.meta.visibility = View.VISIBLE
            holder.binding.meta.text = detail
        }
        val marked = (row is Row.File && row.marked) || (row is Row.Dlna && row.checked)
        holder.binding.check.visibility = if (row is Row.Dlna && row.checked) View.VISIBLE else View.GONE
        holder.binding.root.isSelected = marked
        bindThumb(holder.binding.thumb, row)
        holder.binding.root.setOnClickListener { onClick(holder.row) }
        holder.binding.root.setOnLongClickListener { onLong(holder.row) }
    }

    private fun round(thumb: ImageView) {
        thumb.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = 8f * view.resources.displayMetrics.density
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        thumb.clipToOutline = true
    }

    class Holder(val binding: RowBinding) : RecyclerView.ViewHolder(binding.root) {
        lateinit var row: Row
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = a.stableId == b.stableId
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
    }
}
