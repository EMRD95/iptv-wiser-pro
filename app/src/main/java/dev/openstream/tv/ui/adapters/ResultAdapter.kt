package dev.openstream.tv.ui.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import dev.openstream.tv.R
import dev.openstream.tv.databinding.ItemChannelBinding

data class ResultRow(
    val kind: String,
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: String
)

class ResultAdapter(private val onClick: (ResultRow) -> Unit) : RecyclerView.Adapter<ResultAdapter.VH>() {

    private var items: List<ResultRow> = emptyList()

    class VH(val binding: ItemChannelBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        b.name.text = item.title
        b.num.text = ""
        b.epg.visibility = View.VISIBLE
        b.epg.text = item.subtitle
        if (item.icon.isBlank()) {
            b.logo.setImageResource(
                when (item.kind) {
                    "live" -> R.drawable.ic_live
                    "movie" -> R.drawable.ic_movie
                    else -> R.drawable.ic_series
                }
            )
        } else {
            b.logo.load(item.icon) {
                crossfade(true)
                placeholder(R.drawable.bg_poster)
                error(R.drawable.ic_tv)
            }
        }
        b.channelRoot.setOnClickListener { onClick(item) }
    }

    fun submit(list: List<ResultRow>) {
        items = list
        notifyDataSetChanged()
    }
}
