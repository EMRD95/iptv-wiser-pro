package dev.openstream.tv.ui.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import dev.openstream.tv.R
import dev.openstream.tv.data.db.EpisodeEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.databinding.ItemCategoryBinding
import dev.openstream.tv.databinding.ItemChannelBinding
import dev.openstream.tv.databinding.ItemChannelGridBinding
import dev.openstream.tv.databinding.ItemChipBinding
import dev.openstream.tv.databinding.ItemContinueCardBinding
import dev.openstream.tv.databinding.ItemEpisodeRowBinding
import dev.openstream.tv.databinding.ItemLiveHeaderBinding
import dev.openstream.tv.databinding.ItemPosterBinding
import dev.openstream.tv.databinding.ItemProfileBinding
import dev.openstream.tv.databinding.ItemProgramBinding
import dev.openstream.tv.databinding.ItemSettingBinding
import dev.openstream.tv.databinding.ItemSliderFeaturedBinding
import dev.openstream.tv.util.Format

// ---------------------------------------------------------------------------
// Simple labelled list (categories with optional count, settings menu)
// ---------------------------------------------------------------------------

class LabelAdapter(
    private var items: List<Pair<String, String>>,
    private val onSelect: (String) -> Unit
) : RecyclerView.Adapter<LabelAdapter.VH>() {

    var selectedId: String? = null
    private var counts: Map<String, Int> = emptyMap()
    private val stableIds = HashMap<String, Long>()
    private var nextStableId = 1L

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        val id = items.getOrNull(position)?.first ?: return RecyclerView.NO_ID
        return stableIds.getOrPut(id) { nextStableId++ }
    }

    class VH(val binding: ItemCategoryBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemCategoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_SELECTED }) {
            val id = items.getOrNull(position)?.first ?: return
            holder.binding.categoryRoot.isSelected = id == selectedId
            return
        }
        onBindViewHolder(holder, position)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val (id, label) = items[position]
        val b = holder.binding
        b.categoryName.text = label
        val count = counts[id]
        if (count != null && count > 0) {
            b.categoryCount.visibility = View.VISIBLE
            b.categoryCount.text = count.toString()
        } else {
            b.categoryCount.visibility = View.GONE
        }
        b.categoryRoot.isSelected = id == selectedId
        b.categoryRoot.setOnClickListener { onSelect(id) }
    }

    fun submit(list: List<Pair<String, String>>, newCounts: Map<String, Int> = counts) {
        items = list
        counts = newCounts
        notifyDataSetChanged()
    }

    fun setSelected(id: String?) {
        if (selectedId == id) return
        val oldId = selectedId
        selectedId = id
        val oldPos = if (oldId != null) items.indexOfFirst { it.first == oldId } else -1
        val newPos = if (id != null) items.indexOfFirst { it.first == id } else -1
        if (oldPos >= 0) notifyItemChanged(oldPos, PAYLOAD_SELECTED)
        if (newPos >= 0 && newPos != oldPos) notifyItemChanged(newPos, PAYLOAD_SELECTED)
    }

    companion object {
        private const val PAYLOAD_SELECTED = "selected"
    }
}

// ---------------------------------------------------------------------------
// Chips
// ---------------------------------------------------------------------------

class ChipAdapter(
    private var labels: List<String>,
    private var selected: Int,
    private val onFocus: ((Int) -> Unit)? = null,
    private val onSelect: (Int) -> Unit
) : RecyclerView.Adapter<ChipAdapter.VH>() {

    class VH(val binding: ItemChipBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemChipBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = labels.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.binding.chipText.text = labels[position]
        holder.binding.chipText.isSelected = position == selected
        holder.binding.chipText.setOnClickListener { onSelect(position) }
        holder.binding.chipText.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocus?.invoke(position) }
    }

    fun submit(newLabels: List<String>, newSelected: Int) {
        labels = newLabels
        selected = newSelected
        notifyDataSetChanged()
    }

    fun setSelected(index: Int) {
        if (selected == index) return
        val previous = selected
        selected = index
        if (previous >= 0) notifyItemChanged(previous)
        if (index >= 0) notifyItemChanged(index)
    }

    fun getSelected(): Int = selected
}

// ---------------------------------------------------------------------------
// Posters (movies / series / home rows)
// ---------------------------------------------------------------------------

data class PosterItem(
    val kind: String,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val poster: String = "",
    val rating: String = "",
    val progress: Int = 0,
    val favorite: Boolean = false
)

class PosterAdapter(
    private val onClick: (PosterItem) -> Unit,
    private val onLongClick: ((PosterItem) -> Unit)? = null,
    private val onFocus: ((PosterItem) -> Unit)? = null,
    private val gridMode: Boolean = false
) : RecyclerView.Adapter<PosterAdapter.VH>() {

    private val items: MutableList<PosterItem> = ArrayList()

    class VH(val binding: ItemPosterBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemPosterBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        if (gridMode) {
            val d = parent.resources.displayMetrics.density
            val lp = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val h = (4 * d).toInt()
                marginStart = h
                marginEnd = h
                bottomMargin = (8 * d).toInt()
            }
            b.root.layoutParams = lp
        }
        return VH(b)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        b.title.text = item.title
        if (item.subtitle.isBlank()) {
            b.subtitle.visibility = View.GONE
        } else {
            b.subtitle.visibility = View.VISIBLE
            b.subtitle.text = item.subtitle
        }
        b.poster.load(item.poster.ifBlank { null }) {
            crossfade(true)
            placeholder(R.drawable.bg_poster)
            error(R.drawable.bg_poster)
        }
        val star = Format.ratingStars(item.rating)
        if (star.isEmpty()) {
            b.ratingBadge.visibility = View.GONE
        } else {
            b.ratingBadge.visibility = View.VISIBLE
            b.ratingBadge.text = "★ $star"
        }
        if (item.progress > 0) {
            b.progress.visibility = View.VISIBLE
            b.progress.progress = item.progress.coerceIn(0, 100)
        } else {
            b.progress.visibility = View.GONE
        }
        b.favIcon.visibility = if (item.favorite) View.VISIBLE else View.GONE
        b.posterRoot.setOnClickListener { onClick(item) }
        b.posterRoot.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocus?.invoke(item) }
        b.posterRoot.setOnLongClickListener {
            if (onLongClick != null) {
                onLongClick.invoke(item)
                true
            } else false
        }
    }

    fun submit(list: List<PosterItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun append(more: List<PosterItem>) {
        if (more.isEmpty()) return
        val start = items.size
        items.addAll(more)
        notifyItemRangeInserted(start, more.size)
    }

    fun currentItems(): List<PosterItem> = items
}

// ---------------------------------------------------------------------------
// Continue Watching widescreen card adapter (Smarters Pro home style)
// ---------------------------------------------------------------------------

class ContinuePosterAdapter(
    private val onClick: (PosterItem) -> Unit,
    private val onFocus: ((PosterItem) -> Unit)? = null
) : RecyclerView.Adapter<ContinuePosterAdapter.VH>() {

    private val items: MutableList<PosterItem> = ArrayList()

    class VH(val binding: ItemContinueCardBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemContinueCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        b.title.text = item.title
        b.subtitle.text = item.subtitle
        b.poster.load(item.poster.ifBlank { null }) {
            crossfade(true)
            placeholder(R.drawable.bg_poster)
            error(R.drawable.bg_poster)
        }
        val star = Format.ratingStars(item.rating)
        if (star.isEmpty()) {
            b.ratingBadge.visibility = View.GONE
        } else {
            b.ratingBadge.visibility = View.VISIBLE
            b.ratingBadge.text = "★ $star"
        }
        b.progress.progress = item.progress.coerceIn(0, 100)
        b.posterRoot.setOnClickListener { onClick(item) }
        b.posterRoot.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocus?.invoke(item) }
    }

    fun submit(list: List<PosterItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun append(more: List<PosterItem>) {
        if (more.isEmpty()) return
        val start = items.size
        items.addAll(more)
        notifyItemRangeInserted(start, more.size)
    }

    fun currentItems(): List<PosterItem> = items
}

// ---------------------------------------------------------------------------
// Featured widescreen slider cards (Movies / Series Smarters Pro carousel)
// ---------------------------------------------------------------------------

class FeaturedSliderAdapter(
    private val onClick: (PosterItem) -> Unit,
    private val onFocus: ((PosterItem) -> Unit)? = null
) : RecyclerView.Adapter<FeaturedSliderAdapter.VH>() {

    private val items: MutableList<PosterItem> = ArrayList()

    class VH(val binding: ItemSliderFeaturedBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemSliderFeaturedBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        b.sliderTitle.text = item.title
        if (item.subtitle.isBlank()) {
            b.sliderSub.visibility = View.GONE
        } else {
            b.sliderSub.visibility = View.VISIBLE
            b.sliderSub.text = item.subtitle
        }
        b.sliderPoster.load(item.poster.ifBlank { null }) {
            crossfade(true)
            placeholder(R.drawable.bg_poster)
            error(R.drawable.bg_poster)
        }
        val star = Format.ratingStars(item.rating)
        if (star.isEmpty()) {
            b.sliderRating.visibility = View.GONE
        } else {
            b.sliderRating.visibility = View.VISIBLE
            b.sliderRating.text = "★ $star"
        }
        b.sliderRoot.setOnClickListener { onClick(item) }
        b.sliderRoot.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocus?.invoke(item) }
    }

    fun submit(list: List<PosterItem>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun append(more: List<PosterItem>) {
        if (more.isEmpty()) return
        val start = items.size
        items.addAll(more)
        notifyItemRangeInserted(start, more.size)
    }

    fun currentItems(): List<PosterItem> = items
}

// ---------------------------------------------------------------------------
// Live channels (supports both Smarters Pro grid card and list row mode)
// ---------------------------------------------------------------------------

data class NowNext(val now: String = "", val next: String = "")

/** Optional row wrapper allowing category section headers inside [ChannelAdapter]. */
sealed class LiveRow {
    data class Header(val categoryId: String, val name: String, val count: Int) : LiveRow()
    data class Stream(val entity: LiveStreamEntity) : LiveRow()
}

class ChannelAdapter(
    private val onClick: (LiveStreamEntity) -> Unit,
    private val onLongClick: ((LiveStreamEntity) -> Unit)? = null,
    private val onFocus: ((LiveStreamEntity) -> Unit)? = null,
    private val onGridRightEdge: ((position: Int, nextStreamPos: Int?) -> Boolean)? = null,
    private val onTopEdge: (() -> Boolean)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val rows: MutableList<LiveRow> = ArrayList()
    private var nowNext: Map<String, NowNext> = emptyMap()
    private var favorites: Set<String> = emptySet()
    private var showEpg: Boolean = true
    var gridMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }
    var selectedStreamId: String = ""
    private val fallbackIds = HashMap<String, Long>()
    private var nextFallbackId = -1L

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        val row = rows.getOrNull(position) ?: return RecyclerView.NO_ID
        return when (row) {
            is LiveRow.Stream -> {
                if (row.entity.id > 0L) row.entity.id
                else fallbackIds.getOrPut("S:${row.entity.streamId}") { nextFallbackId-- }
            }
            is LiveRow.Header -> fallbackIds.getOrPut("H:${row.categoryId}") { nextFallbackId-- }
        }
    }

    class ListVH(val binding: ItemChannelBinding) : RecyclerView.ViewHolder(binding.root)
    class GridVH(val binding: ItemChannelGridBinding) : RecyclerView.ViewHolder(binding.root)
    class HeaderVH(val binding: ItemLiveHeaderBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is LiveRow.Header -> TYPE_HEADER
        is LiveRow.Stream -> if (gridMode) TYPE_GRID else TYPE_LIST
    }

    var gridSpanCount: Int = 4

    fun isHeader(position: Int): Boolean = rows.getOrNull(position) is LiveRow.Header

    private fun isEndOfGridRow(position: Int): Boolean {
        val next = rows.getOrNull(position + 1) ?: return true
        if (next is LiveRow.Header) return true
        // Count how many consecutive Stream rows belong to this section up to `position`.
        var start = position
        while (start > 0 && rows[start - 1] is LiveRow.Stream) start--
        val col = (position - start) % gridSpanCount.coerceAtLeast(1)
        return col == gridSpanCount.coerceAtLeast(1) - 1
    }

    /** True when [position] sits on the topmost focusable row (skipping any leading section header). */
    fun isInFirstStreamRow(position: Int): Boolean {
        if (position < 0 || position >= rows.size || rows[position] !is LiveRow.Stream) return false
        if (!gridMode) return (0 until position).none { rows[it] is LiveRow.Stream }
        var sectionStart = position
        while (sectionStart > 0 && rows[sectionStart - 1] is LiveRow.Stream) sectionStart--
        if ((0 until sectionStart).any { rows[it] is LiveRow.Stream }) return false
        return (position - sectionStart) < gridSpanCount.coerceAtLeast(1)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderVH(ItemLiveHeaderBinding.inflate(inflater, parent, false))
            TYPE_GRID -> GridVH(ItemChannelGridBinding.inflate(inflater, parent, false))
            else -> ListVH(ItemChannelBinding.inflate(inflater, parent, false))
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_META }) {
            val row = rows.getOrNull(position) as? LiveRow.Stream ?: return
            bindStreamMeta(holder, row.entity)
            return
        }
        onBindViewHolder(holder, position)
    }

    private fun bindStreamMeta(holder: RecyclerView.ViewHolder, item: LiveStreamEntity) {
        val isFav = favorites.contains(item.streamId)
        val nn = nowNext[item.streamId]
        val isSel = item.streamId == selectedStreamId
        when (holder) {
            is GridVH -> {
                val b = holder.binding
                b.favDot.visibility = if (isFav) View.VISIBLE else View.GONE
                if (showEpg && nn != null && nn.now.isNotBlank()) {
                    b.epg.visibility = View.VISIBLE
                    b.epg.text = nn.now
                } else {
                    b.epg.visibility = View.GONE
                }
                b.channelRoot.isSelected = isSel
            }
            is ListVH -> {
                val b = holder.binding
                b.favDot.visibility = if (isFav) View.VISIBLE else View.GONE
                if (showEpg && nn != null && (nn.now.isNotBlank() || nn.next.isNotBlank())) {
                    b.epg.visibility = View.VISIBLE
                    b.epg.text = listOf(nn.now, nn.next).filter { it.isNotBlank() }.joinToString("   ·   ")
                } else {
                    b.epg.visibility = View.GONE
                }
                b.channelRoot.isSelected = isSel
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is LiveRow.Header -> {
                val b = (holder as HeaderVH).binding
                b.headerTitle.text = row.name
                if (row.count > 0) {
                    b.headerCount.visibility = View.VISIBLE
                    b.headerCount.text = row.count.toString()
                } else {
                    b.headerCount.visibility = View.GONE
                }
            }
            is LiveRow.Stream -> {
                val item = row.entity
                val isFav = favorites.contains(item.streamId)
                val nn = nowNext[item.streamId]
                val isSel = item.streamId == selectedStreamId
                when (holder) {
                    is GridVH -> {
                        val b = holder.binding
                        b.name.text = item.name
                        b.num.text = if (item.num > 0) item.num.toString() else ""
                        b.favDot.visibility = if (isFav) View.VISIBLE else View.GONE
                        if (item.icon.isBlank()) {
                            b.logo.setImageResource(R.drawable.ic_tv)
                        } else {
                            b.logo.load(item.icon) {
                                crossfade(true)
                                placeholder(R.drawable.ic_tv)
                                error(R.drawable.ic_tv)
                            }
                        }
                        if (showEpg && nn != null && nn.now.isNotBlank()) {
                            b.epg.visibility = View.VISIBLE
                            b.epg.text = nn.now
                        } else {
                            b.epg.visibility = View.GONE
                        }
                        b.channelRoot.isSelected = isSel
                        b.channelRoot.setOnClickListener { onClick(item) }
                        b.channelRoot.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocus?.invoke(item) }
                        b.channelRoot.setOnLongClickListener {
                            if (onLongClick != null) {
                                onLongClick.invoke(item)
                                true
                            } else false
                        }
                        b.channelRoot.setOnKeyListener { _, keyCode, event ->
                            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                                val pos = holder.bindingAdapterPosition
                                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP &&
                                    onTopEdge != null &&
                                    pos != RecyclerView.NO_POSITION &&
                                    isInFirstStreamRow(pos)
                                ) {
                                    return@setOnKeyListener onTopEdge.invoke()
                                }
                                if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT &&
                                    gridMode &&
                                    onGridRightEdge != null &&
                                    pos != RecyclerView.NO_POSITION &&
                                    isEndOfGridRow(pos)
                                ) {
                                    val nextPos = ((pos + 1) until rows.size).firstOrNull { rows[it] is LiveRow.Stream }
                                    return@setOnKeyListener onGridRightEdge.invoke(pos, nextPos)
                                }
                            }
                            false
                        }
                    }
                    is ListVH -> {
                        val b = holder.binding
                        b.name.text = item.name
                        b.num.text = if (item.num > 0) item.num.toString() else ""
                        b.favDot.visibility = if (isFav) View.VISIBLE else View.GONE
                        if (item.icon.isBlank()) {
                            b.logo.setImageResource(R.drawable.ic_tv)
                        } else {
                            b.logo.load(item.icon) {
                                crossfade(true)
                                placeholder(R.drawable.ic_tv)
                                error(R.drawable.ic_tv)
                            }
                        }
                        if (showEpg && nn != null && (nn.now.isNotBlank() || nn.next.isNotBlank())) {
                            b.epg.visibility = View.VISIBLE
                            b.epg.text = listOf(nn.now, nn.next).filter { it.isNotBlank() }.joinToString("   ·   ")
                        } else {
                            b.epg.visibility = View.GONE
                        }
                        b.channelRoot.isSelected = isSel
                        b.channelRoot.setOnClickListener { onClick(item) }
                        b.channelRoot.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) onFocus?.invoke(item) }
                        b.channelRoot.setOnLongClickListener {
                            if (onLongClick != null) {
                                onLongClick.invoke(item)
                                true
                            } else false
                        }
                        b.channelRoot.setOnKeyListener { _, keyCode, event ->
                            if (event.action == android.view.KeyEvent.ACTION_DOWN &&
                                keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP &&
                                onTopEdge != null
                            ) {
                                val pos = holder.bindingAdapterPosition
                                if (pos != RecyclerView.NO_POSITION && isInFirstStreamRow(pos)) {
                                    return@setOnKeyListener onTopEdge.invoke()
                                }
                            }
                            false
                        }
                    }
                }
            }
        }
    }

    fun submit(
        list: List<LiveStreamEntity>,
        epg: Map<String, NowNext> = nowNext,
        show: Boolean = showEpg,
        favIds: Set<String> = favorites
    ) {
        rows.clear()
        list.forEach { rows.add(LiveRow.Stream(it)) }
        nowNext = epg
        showEpg = show
        favorites = favIds
        notifyDataSetChanged()
    }

    fun submitRows(
        newRows: List<LiveRow>,
        epg: Map<String, NowNext> = nowNext,
        show: Boolean = showEpg,
        favIds: Set<String> = favorites
    ) {
        rows.clear()
        rows.addAll(newRows)
        nowNext = epg
        showEpg = show
        favorites = favIds
        notifyDataSetChanged()
    }

    fun appendRows(moreRows: List<LiveRow>, epg: Map<String, NowNext> = nowNext) {
        if (moreRows.isEmpty()) return
        nowNext = epg
        val start = rows.size
        rows.addAll(moreRows)
        notifyItemRangeInserted(start, moreRows.size)
    }

    fun updateSelected(streamId: String) {
        if (selectedStreamId == streamId) return
        val oldId = selectedStreamId
        selectedStreamId = streamId
        val oldPos = if (oldId.isNotEmpty()) findPositionById(oldId) else -1
        val newPos = if (streamId.isNotEmpty()) findPositionById(streamId) else -1
        if (oldPos >= 0) notifyItemChanged(oldPos, PAYLOAD_META)
        if (newPos >= 0 && newPos != oldPos) notifyItemChanged(newPos, PAYLOAD_META)
    }

    fun updateMeta(epg: Map<String, NowNext>, show: Boolean, favIds: Set<String>) {
        val prevEpg = nowNext
        val prevShow = showEpg
        val prevFav = favorites
        nowNext = epg
        showEpg = show
        favorites = favIds
        if (rows.isEmpty()) return
        if (prevShow != show) {
            notifyItemRangeChanged(0, rows.size, PAYLOAD_META)
            return
        }
        for (i in rows.indices) {
            val row = rows[i] as? LiveRow.Stream ?: continue
            val sid = row.entity.streamId
            if (prevFav.contains(sid) != favIds.contains(sid) || prevEpg[sid] != epg[sid]) {
                notifyItemChanged(i, PAYLOAD_META)
            }
        }
    }

    fun findPositionById(streamId: String): Int =
        rows.indexOfFirst { it is LiveRow.Stream && it.entity.streamId == streamId }

    fun findFirstStreamPosition(): Int =
        rows.indexOfFirst { it is LiveRow.Stream }

    fun itemAt(position: Int): LiveStreamEntity? = (rows.getOrNull(position) as? LiveRow.Stream)?.entity

    companion object {
        private const val TYPE_LIST = 0
        private const val TYPE_GRID = 1
        private const val TYPE_HEADER = 2
        private const val PAYLOAD_META = "meta"
    }
}

// ---------------------------------------------------------------------------
// EPG programmes
// ---------------------------------------------------------------------------

data class ProgramRow(
    val title: String,
    val desc: String,
    val startUtc: Long,
    val endUtc: Long,
    val channelId: String = "",
    val hasReminder: Boolean = false,
    val key: String = ""
)

class ProgramAdapter(
    private val onClick: (ProgramRow) -> Unit,
    private val onLongClick: ((ProgramRow) -> Unit)? = null
) : RecyclerView.Adapter<ProgramAdapter.VH>() {

    private var items: List<ProgramRow> = emptyList()
    private var currentKey: String? = null

    class VH(val binding: ItemProgramBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemProgramBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        b.time.text = Format.clock(item.startUtc)
        val mins = ((item.endUtc - item.startUtc) / 60000).coerceAtLeast(1).toInt()
        b.duration.text = holder.binding.root.context.getString(R.string.epg_duration_min, mins)
        b.programTitle.text = item.title.ifBlank { "—" }
        b.desc.text = item.desc
        b.desc.visibility = if (item.desc.isBlank()) View.GONE else View.VISIBLE
        b.reminderIcon.visibility = if (item.hasReminder) View.VISIBLE else View.GONE
        val isNow = currentKey != null && item.key == currentKey
        b.programRoot.isSelected = isNow
        b.programRoot.setOnClickListener { onClick(item) }
        b.programRoot.setOnLongClickListener {
            if (onLongClick != null) {
                onLongClick.invoke(item)
                true
            } else false
        }
    }

    fun submit(list: List<ProgramRow>, nowKey: String? = null) {
        items = list
        currentKey = nowKey
        notifyDataSetChanged()
    }
}

// ---------------------------------------------------------------------------
// Episodes
// ---------------------------------------------------------------------------

data class EpisodeItem(
    val entity: EpisodeEntity,
    val progress: Int = 0,
    val resumeMs: Long = 0,
    val completed: Boolean = false
)

class EpisodeAdapter(
    private val onClick: (EpisodeItem) -> Unit
) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

    private var items: List<EpisodeItem> = emptyList()

    class VH(val binding: ItemEpisodeRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemEpisodeRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val e = item.entity
        val b = holder.binding
        b.title.text = e.title.ifBlank { "${e.season}x${e.episode}" }
        b.subtitle.text = "S${e.season} · E${e.episode}" + if (e.durationSecs > 0) " · ${Format.durationHuman(e.durationSecs)}" else ""
        if (e.plot.isBlank()) b.plot.visibility = View.GONE else {
            b.plot.visibility = View.VISIBLE
            b.plot.text = e.plot
        }
        if (e.icon.isBlank()) {
            b.thumb.setImageResource(R.drawable.bg_poster)
        } else {
            b.thumb.load(e.icon) {
                crossfade(true)
                placeholder(R.drawable.bg_poster)
                error(R.drawable.bg_poster)
            }
        }
        if (e.durationSecs > 0 && item.progress <= 0 && !item.completed) {
            b.duration.visibility = View.VISIBLE
            b.duration.text = Format.durationHuman(e.durationSecs)
        } else b.duration.visibility = View.GONE
        if (item.completed || item.progress > 0) {
            b.progress.visibility = View.VISIBLE
            b.progress.progress = if (item.completed) 100 else item.progress.coerceIn(0, 100)
        } else b.progress.visibility = View.GONE
        b.episodeRoot.setOnClickListener { onClick(item) }
    }

    fun submit(list: List<EpisodeItem>) {
        items = list
        notifyDataSetChanged()
    }
}

// ---------------------------------------------------------------------------
// Settings rows
// ---------------------------------------------------------------------------

sealed class SettingRow {
    abstract val key: String
    abstract val title: String

    data class Toggle(override val key: String, override val title: String, val summary: String? = null, val checked: Boolean) : SettingRow()
    data class Value(override val key: String, override val title: String, val value: String, val summary: String? = null) : SettingRow()
    data class Action(override val key: String, override val title: String, val summary: String? = null) : SettingRow()
}

class SettingAdapter(
    private var rows: List<SettingRow>,
    private val onClick: (SettingRow) -> Unit,
    private val onToggle: (SettingRow.Toggle, Boolean) -> Unit
) : RecyclerView.Adapter<SettingAdapter.VH>() {

    class VH(val binding: ItemSettingBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemSettingBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = rows[position]
        val b = holder.binding
        b.settingSwitch.setOnCheckedChangeListener(null)
        b.settingSwitch.visibility = View.GONE
        b.settingValue.visibility = View.GONE
        b.settingChevron.visibility = View.GONE
        b.settingSubtitle.visibility = View.GONE

        when (row) {
            is SettingRow.Toggle -> {
                b.settingTitle.text = row.title
                if (row.summary != null) {
                    b.settingSubtitle.visibility = View.VISIBLE
                    b.settingSubtitle.text = row.summary
                }
                b.settingSwitch.visibility = View.VISIBLE
                b.settingSwitch.isChecked = row.checked
                b.settingSwitch.setOnCheckedChangeListener { _, checked -> onToggle(row, checked) }
                b.settingRoot.setOnClickListener { onToggle(row, !row.checked) }
            }
            is SettingRow.Value -> {
                b.settingTitle.text = row.title
                b.settingValue.visibility = View.VISIBLE
                b.settingValue.text = row.value
                if (row.summary != null) {
                    b.settingSubtitle.visibility = View.VISIBLE
                    b.settingSubtitle.text = row.summary
                }
                b.settingChevron.visibility = View.VISIBLE
                b.settingRoot.setOnClickListener { onClick(row) }
            }
            is SettingRow.Action -> {
                b.settingTitle.text = row.title
                if (row.summary != null) {
                    b.settingSubtitle.visibility = View.VISIBLE
                    b.settingSubtitle.text = row.summary
                }
                b.settingChevron.visibility = View.VISIBLE
                b.settingRoot.setOnClickListener { onClick(row) }
            }
        }
    }

    fun submit(list: List<SettingRow>) {
        rows = list
        notifyDataSetChanged()
    }
}

// ---------------------------------------------------------------------------
// Profiles (Smarters Pro account card layout)
// ---------------------------------------------------------------------------

class ProfileAdapter(
    private var items: List<ProfileEntity>,
    private var activeId: Long,
    private val onClick: (ProfileEntity) -> Unit,
    private val onLongClick: ((ProfileEntity) -> Unit)? = null
) : RecyclerView.Adapter<ProfileAdapter.VH>() {

    class VH(val binding: ItemProfileBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemProfileBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val p = items[position]
        val b = holder.binding
        val ctx = b.root.context
        b.profileTitle.text = p.name
        b.profileMeta.text = when (p.type) {
            "xtream" -> "Xtream Codes · ${p.serverUrl}"
            "stalker" -> "MAG / Stalker · ${p.serverUrl}"
            else -> "M3U playlist"
        }
        b.profileBadge.visibility = if (p.id == activeId) View.VISIBLE else View.GONE
        b.profileRoot.isSelected = p.id == activeId
        if (p.type == "xtream") {
            val exp = Format.epochSecondsToMillis(p.expDate)
            val expiry = if (exp > 0) Format.dateOnly(exp) else ctx.getString(R.string.account_unknown)
            val trial = if (p.isTrial) ctx.getString(R.string.account_yes) else ctx.getString(R.string.account_no)
            b.profileAccount.text = buildString {
                append("${ctx.getString(R.string.field_username)}: ${p.username}\n")
                append("${ctx.getString(R.string.account_status)}: ${p.status.ifBlank { "?" }}  ·  ")
                append("${ctx.getString(R.string.account_expiry_label)}: $expiry\n")
                append("${ctx.getString(R.string.account_is_trial)}: $trial  ·  ")
                append("${ctx.getString(R.string.account_connections_active)}: ${p.activeCons.ifBlank { "0" }} / ${p.maxConnections.ifBlank { "?" }}")
            }
        } else if (p.type == "stalker") {
            val exp = Format.epochSecondsToMillis(p.expDate)
            val expiry = if (exp > 0) Format.dateOnly(exp) else ctx.getString(R.string.account_unknown)
            b.profileAccount.text = buildString {
                append("MAC: ${p.username}\n")
                append("${ctx.getString(R.string.account_status)}: ${p.status.ifBlank { "?" }}  ·  ")
                append("${ctx.getString(R.string.account_expiry_label)}: $expiry")
            }
        } else {
            b.profileAccount.text = if (p.lastSyncAt > 0) ctx.getString(R.string.home_last_sync, Format.dateShort(p.lastSyncAt)) else "Not synced yet"
        }
        b.profileRoot.setOnClickListener { onClick(p) }
        b.profileRoot.setOnLongClickListener {
            if (onLongClick != null) {
                onLongClick.invoke(p)
                true
            } else false
        }
    }

    fun submit(list: List<ProfileEntity>, active: Long) {
        items = list
        activeId = active
        notifyDataSetChanged()
    }
}
