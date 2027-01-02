package dev.openstream.tv.ui.live

import android.content.res.Configuration
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.db.EpgEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.LiveCategoryEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.databinding.FragmentLiveBinding
import dev.openstream.tv.ui.Nav
import dev.openstream.tv.ui.adapters.ChannelAdapter
import dev.openstream.tv.ui.adapters.LabelAdapter
import dev.openstream.tv.ui.adapters.LiveRow
import dev.openstream.tv.ui.adapters.NowNext
import dev.openstream.tv.ui.common.ToastHelper
import dev.openstream.tv.util.Format
import dev.openstream.tv.util.ParentalFilter
import dev.openstream.tv.util.isCategoryRestricted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class LiveFragment : Fragment() {

    private var _b: FragmentLiveBinding? = null
    private val b get() = _b!!
    private val prefs by lazy { requireContext().container.prefs }
    private val db by lazy { requireContext().container.db }
    private val repo by lazy { requireContext().container.repo }

    private var profileId = 0L
    /** Null until initial category auto-selection chooses the first real category (Smarters Pro parity). */
    private var selectedCategory: String? = null
    private var loadedChannels: MutableList<LiveStreamEntity> = ArrayList()
    private var recentChannels: List<LiveStreamEntity> = emptyList()
    private var categoryCounts: Map<String, Int> = emptyMap()
    private var categoryNames: Map<String, String> = emptyMap()
    private var totalLiveCount: Int = 0
    private var filterText: String = ""
    private var categoryFilterText: String = ""
    private var categories: List<LiveCategoryEntity> = emptyList()
    private var epgWindow: List<EpgEntity> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var showEpg: Boolean = true
    private var isGridMode: Boolean = true
    private var showingChannelsOnPhone: Boolean = false

    private var categoryAdapter: LabelAdapter? = null
    private var channelAdapter: ChannelAdapter? = null
    private var loadChannelsJob: Job? = null
    private var loadingPage = false
    private var hasMorePages = false
    private var nextOffset = 0
    private var lastGroupedCatId: String? = null

    private var previewPlayer: ExoPlayer? = null
    private var previewJob: Job? = null
    private var previewStreamId: String = ""
    private var focusedStreamId: String = ""
    private var previewPanelEnabled = false
    private var lastParentalSig: String = ""

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            showCategoriesOnPhone()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentLiveBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        profileId = prefs.activeProfileId
        lastParentalSig = ParentalFilter.signature(prefs)
        showEpg = prefs.showEpgInList
        previewPanelEnabled = isWideOrLandscape()
        isGridMode = previewPanelEnabled

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        setupLists()
        setupPreview()
        updateEpgFilterButton()
        b.btnToggleEpgOnly.setOnClickListener { toggleEpgOnlyFilter() }
        b.btnManageCategories.setOnClickListener {
            (activity as? androidx.appcompat.app.AppCompatActivity)?.let { act ->
                dev.openstream.tv.ui.common.CategoryManagerDialog.show(act, db, profileId, "live")
            }
        }
        if (!previewPanelEnabled) showCategoriesOnPhone()
        observeEverything()

        viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                delay(60_000)
                if (_b != null) refreshEpgMeta()
            }
        }
    }

    private fun isWideOrLandscape(): Boolean {
        val cfg = resources.configuration
        val tv = (cfg.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        return tv || cfg.orientation == Configuration.ORIENTATION_LANDSCAPE || cfg.smallestScreenWidthDp >= 600
    }

    private fun setupLists() {
        categoryAdapter = LabelAdapter(emptyList()) { id ->
            selectedCategory = id
            categoryAdapter?.setSelected(id)
            if (!previewPanelEnabled) showChannelsOnPhone(id)
            loadChannels(reset = true, scrollToTop = true, focusFirst = true)
        }
        b.categories.layoutManager = LinearLayoutManager(requireContext())
        b.categories.itemAnimator = null
        b.categories.preserveFocusAfterLayout = true
        b.categories.adapter = categoryAdapter

        b.btnBackCategories.setOnClickListener { showCategoriesOnPhone() }

        channelAdapter = ChannelAdapter(
            onClick = { stream ->
                if (previewPanelEnabled && stream.streamId != previewStreamId) {
                    previewChannel(stream)
                    updateEpgPanel(stream)
                    channelAdapter?.updateSelected(stream.streamId)
                } else {
                    releasePreviewPlayer()
                    Nav.playLive(
                        requireContext(),
                        profileId,
                        stream,
                        randomScopeAll = selectedCategory == CATEGORY_ALL
                    )
                }
            },
            onLongClick = { stream -> toggleFavorite(stream) },
            onFocus = { stream ->
                focusedStreamId = stream.streamId
                previewChannel(stream)
                updateEpgPanel(stream)
            },
            onGridRightEdge = { _, nextStreamPos ->
                if (nextStreamPos != null) {
                    focusChannelPosition(nextStreamPos)
                    true
                } else {
                    if (!loadingPage && hasMorePages && filterText.isBlank()) {
                        loadChannels(reset = false)
                    }
                    true
                }
            },
            onTopEdge = {
                val binding = _b ?: return@ChannelAdapter false
                binding.channels.scrollToPosition(0)
                binding.filter.requestFocus()
            }
        )
        applyChannelLayoutMode()
        b.channels.itemAnimator = null
        b.channels.preserveFocusAfterLayout = true
        b.channels.adapter = channelAdapter
        b.channels.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || loadingPage || !hasMorePages || filterText.isNotBlank()) return
                val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val last = lm.findLastVisibleItemPosition()
                if (last >= lm.itemCount - 24) {
                    loadChannels(reset = false)
                }
            }
        })

        b.btnSortChannels.setOnClickListener { showSortDialog() }
        updateSortButton()

        b.btnToggleView.setOnClickListener {
            isGridMode = !isGridMode
            applyChannelLayoutMode()
        }

        b.btnRandomChannel.setOnClickListener { openRandomChannel() }

        b.btnFavChannel.setOnClickListener {
            val stream = loadedChannels.firstOrNull { it.streamId == previewStreamId }
            if (stream != null) toggleFavorite(stream)
        }

        b.filter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                filterText = s?.toString()?.trim() ?: ""
                loadChannels(reset = true)
            }
        })

        b.filterCategories.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                categoryFilterText = s?.toString()?.trim() ?: ""
                bindCategories()
            }
        })
    }

    private fun showCategoriesOnPhone() {
        if (_b == null || previewPanelEnabled) return
        showingChannelsOnPhone = false
        backCallback.isEnabled = false
        b.catsPanel.visibility = View.VISIBLE
        b.channelsPanel.visibility = View.GONE
    }

    private fun showChannelsOnPhone(catId: String) {
        if (_b == null || previewPanelEnabled) return
        showingChannelsOnPhone = true
        backCallback.isEnabled = true
        b.catsPanel.visibility = View.GONE
        b.channelsPanel.visibility = View.VISIBLE
        b.selectedCategoryTitle.text = labelForCategory(catId)
    }

    private fun labelForCategory(catId: String): String = when (catId) {
        CATEGORY_ALL -> getString(R.string.category_all)
        CATEGORY_RECENT -> getString(R.string.category_recent)
        CATEGORY_FAV -> getString(R.string.category_favorites)
        else -> categoryNames[catId] ?: getString(R.string.live_categories)
    }

    private fun focusChannelPosition(pos: Int) {
        if (_b == null || pos < 0) return
        val rv = b.channels
        val vh = rv.findViewHolderForAdapterPosition(pos)
        if (vh != null) {
            vh.itemView.requestFocus()
            return
        }
        rv.scrollToPosition(pos)
        rv.post {
            if (_b != null) {
                rv.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
            }
        }
    }

    private fun updateSortButton() {
        val binding = _b ?: return
        val active = prefs.liveSort != LiveEpgFilter.SORT_DEFAULT
        val tintColor = androidx.core.content.ContextCompat.getColor(
            requireContext(),
            if (active) R.color.primaryLight else R.color.white
        )
        androidx.core.widget.ImageViewCompat.setImageTintList(
            binding.btnSortChannels,
            android.content.res.ColorStateList.valueOf(tintColor)
        )
        val label = when (prefs.liveSort) {
            LiveEpgFilter.SORT_NAME -> getString(R.string.sort_name)
            LiveEpgFilter.SORT_NUMBER -> getString(R.string.sort_number)
            else -> getString(R.string.sort_default)
        }
        binding.btnSortChannels.contentDescription = getString(R.string.sort_label, label)
    }

    private fun showSortDialog() {
        val ctx = context ?: return
        val keys = arrayOf(LiveEpgFilter.SORT_DEFAULT, LiveEpgFilter.SORT_NAME, LiveEpgFilter.SORT_NUMBER)
        val labels = arrayOf(
            getString(R.string.sort_default),
            getString(R.string.sort_name),
            getString(R.string.sort_number)
        )
        val checked = keys.indexOf(prefs.liveSort).coerceAtLeast(0)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx, R.style.Theme_OpenStream_Dialog)
            .setTitle(R.string.sort_channels)
            .setSingleChoiceItems(labels, checked) { dlg, which ->
                val next = keys[which]
                if (prefs.liveSort != next) {
                    prefs.liveSort = next
                    updateSortButton()
                    loadChannels(reset = true, scrollToTop = true)
                }
                dlg.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun applyChannelLayoutMode() {
        val ctx = context ?: return
        val span = if (previewPanelEnabled) 4 else 2
        channelAdapter?.gridMode = isGridMode
        channelAdapter?.gridSpanCount = span
        b.channels.layoutManager = if (isGridMode) {
            GridLayoutManager(ctx, span).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int =
                        if (channelAdapter?.isHeader(position) == true) span else 1
                }
            }
        } else {
            LinearLayoutManager(ctx)
        }
        b.btnToggleView.setImageResource(if (isGridMode) R.drawable.ic_list else R.drawable.ic_grid)
    }

    private fun ensurePreviewPlayer(): ExoPlayer? {
        previewPlayer?.let { return it }
        val ctx = context ?: return null
        val binding = _b ?: return null
        val p = try {
            ExoPlayer.Builder(ctx).build().also { it.volume = 0.6f }
        } catch (_: Exception) {
            null
        }
        previewPlayer = p
        binding.previewPlayer.player = p
        return p
    }

    private fun setupPreview() {
        if (!previewPanelEnabled) {
            b.previewPanel.visibility = View.GONE
            return
        }
        b.previewPanel.visibility = View.VISIBLE
        b.previewPlayer.isFocusable = false
        b.previewPlayer.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        b.btnLiveEpg.setOnClickListener {
            val stream = loadedChannels.firstOrNull { it.streamId == previewStreamId }
            if (stream != null) {
                Nav.epg(requireContext(), profileId, stream.epgChannelId, stream.streamId)
            } else {
                Nav.epg(requireContext(), profileId)
            }
        }
        b.previewPanel.setOnClickListener {
            val stream = loadedChannels.firstOrNull { it.streamId == previewStreamId }
            if (stream != null) {
                releasePreviewPlayer()
                Nav.playLive(
                    requireContext(),
                    profileId,
                    stream,
                    randomScopeAll = selectedCategory == CATEGORY_ALL
                )
            }
        }
    }

    private fun observeEverything() {
        viewLifecycleOwner.lifecycleScope.launch {
            db.liveDao().observeCategories(profileId).collect { list ->
                val prevCatIds = categories.map { it.categoryId }
                val prevSelected = selectedCategory
                categories = list
                categoryNames = list.associate { it.categoryId to it.name }
                refreshCounts()
                ensureDefaultCategory()
                bindCategories()
                val catsChanged = list.map { it.categoryId } != prevCatIds || prevSelected != selectedCategory
                if ((previewPanelEnabled || showingChannelsOnPhone) && (loadedChannels.isEmpty() || catsChanged)) {
                    loadChannels(reset = true, scrollToTop = loadedChannels.isEmpty())
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            db.favoriteDao().observeKind(profileId, "live").collect { list ->
                favorites = withContext(Dispatchers.IO) {
                    ParentalFilter.filterFavorites(db, profileId, prefs, list).map { it.streamId }.toSet()
                }
                bindCategories()
                if (selectedCategory == CATEGORY_FAV) loadChannels(reset = true) else refreshEpgMeta()
                updateFavButtonState()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val now = System.currentTimeMillis()
            db.epgDao().observeWindow(profileId, now - 30 * 60_000L, now + 8 * 3_600_000L).collect { list ->
                epgWindow = list
                refreshEpgMeta()
                val cur = loadedChannels.firstOrNull { it.streamId == previewStreamId } ?: loadedChannels.firstOrNull()
                if (cur != null) updateEpgPanel(cur)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            db.recentLiveDao().observe(profileId, 40).collect { recents ->
                val resolved = withContext(Dispatchers.IO) {
                    val filtered = ParentalFilter.filterRecentLive(db, profileId, prefs, recents)
                    filtered.mapNotNull { r -> db.liveDao().byStreamId(profileId, r.streamId) }
                }
                recentChannels = resolved
                bindCategories()
                if (selectedCategory == CATEGORY_RECENT) loadChannels(reset = true)
            }
        }
    }

    private fun updateEpgFilterButton() {
        val active = prefs.hideLiveWithoutEpg
        b.btnToggleEpgOnly.isSelected = active
        b.btnToggleEpgOnly.alpha = if (active) 1f else 0.72f
    }

    private fun toggleEpgOnlyFilter() {
        val next = !prefs.hideLiveWithoutEpg
        prefs.hideLiveWithoutEpg = next
        updateEpgFilterButton()
        viewLifecycleOwner.lifecycleScope.launch {
            val hasData = withContext(Dispatchers.IO) { db.liveDao().hasEpgData(profileId) > 0 }
            refreshCounts()
            bindCategories()
            loadChannels(reset = true)
            val msgRes = when {
                !next -> R.string.live_epg_only_off
                hasData -> R.string.live_epg_only_on
                else -> R.string.live_epg_only_on_id_only
            }
            ToastHelper.show(requireContext(), getString(msgRes))
        }
    }

    private fun blockedLiveArg(): List<String>? =
        if (ParentalFilter.isActive(prefs)) ParentalFilter.sqlBlockedArg(prefs, "live") else null

    private suspend fun refreshCounts() {
        val blocked = blockedLiveArg()
        val raw = withContext(Dispatchers.IO) {
            LiveEpgFilter.categoryCounts(db, profileId, prefs.hideLiveWithoutEpg, blocked)
        }
        categoryCounts = raw.associate { it.categoryId to it.cnt }
        totalLiveCount = categoryCounts.values.sum()
    }

    private fun visibleCategories(): List<LiveCategoryEntity> {
        val parentalOn = ParentalFilter.isActive(prefs)
        return categories.filter {
            !it.hidden && (!parentalOn || !prefs.isCategoryRestricted("live", it.categoryId, it.restricted))
        }
    }

    private fun ensureDefaultCategory() {
        if (selectedCategory != null) return
        val firstReal = visibleCategories().firstOrNull { (categoryCounts[it.categoryId] ?: 0) > 0 }
            ?: visibleCategories().firstOrNull()
        selectedCategory = firstReal?.categoryId ?: CATEGORY_ALL
    }

    private fun bindCategories() {
        if (_b == null) return
        val vis = visibleCategories()
        val items = ArrayList<Pair<String, String>>(vis.size + 3)
        val counts = HashMap<String, Int>(vis.size + 3)

        // Real categories first or All after meta categories? Match Smarters Pro: Favorites, Recent, All (grouped), then categories.
        if (favorites.isNotEmpty()) {
            items.add(CATEGORY_FAV to getString(R.string.category_favorites))
            counts[CATEGORY_FAV] = favorites.size
        }
        if (recentChannels.isNotEmpty()) {
            items.add(CATEGORY_RECENT to getString(R.string.category_recent))
            counts[CATEGORY_RECENT] = recentChannels.size
        }
        items.add(CATEGORY_ALL to getString(R.string.category_all))
        counts[CATEGORY_ALL] = totalLiveCount
        vis.forEach { c ->
            items.add(c.categoryId to c.name)
            counts[c.categoryId] = categoryCounts[c.categoryId] ?: 0
        }

        val filtered = if (categoryFilterText.isBlank()) items else {
            val q = categoryFilterText.lowercase()
            items.filter { it.second.lowercase().contains(q) }
        }
        categoryAdapter?.submit(filtered, counts)
        categoryAdapter?.setSelected(selectedCategory)
    }

    private fun loadChannels(reset: Boolean, scrollToTop: Boolean = true, focusFirst: Boolean = false) {
        val cat = selectedCategory ?: return
        val query = filterText
        if (!reset && (loadingPage || !hasMorePages)) return

        val hadChannelFocus = reset && !scrollToTop && b.channels.hasFocus()
        val restoreId = focusedStreamId.ifBlank { previewStreamId }

        if (reset) {
            loadChannelsJob?.cancel()
            loadingPage = false
            hasMorePages = false
            nextOffset = 0
            lastGroupedCatId = null
        }

        val offset = nextOffset
        loadingPage = true
        loadChannelsJob = viewLifecycleOwner.lifecycleScope.launch {
            val epgOnly = prefs.hideLiveWithoutEpg
            val blocked = blockedLiveArg()
            val sort = prefs.liveSort
            val (streams, isGrouped) = withContext(Dispatchers.IO) {
                if (query.isNotBlank()) {
                    val found = LiveEpgFilter.search(db, profileId, query, epgOnly, blocked, sort)
                    if (cat == CATEGORY_ALL) {
                        found to false
                    } else {
                        val sorted = when (sort) {
                            LiveEpgFilter.SORT_NAME -> found.sortedWith(compareBy({ categoryOrder(it.categoryId) }, { it.name.lowercase() }))
                            LiveEpgFilter.SORT_NUMBER -> found.sortedWith(compareBy({ categoryOrder(it.categoryId) }, { if (it.num > 0) it.num else Int.MAX_VALUE }, { it.name.lowercase() }))
                            else -> found.sortedWith(compareBy({ categoryOrder(it.categoryId) }, { it.position }, { it.name.lowercase() }))
                        }
                        sorted to true
                    }
                } else {
                    when (cat) {
                        CATEGORY_RECENT -> recentChannels to false
                        CATEGORY_FAV -> {
                            val favStreams = favorites.mapNotNull { id -> db.liveDao().byStreamId(profileId, id) }
                            val sorted = when (sort) {
                                LiveEpgFilter.SORT_NAME -> favStreams.sortedBy { it.name.lowercase() }
                                LiveEpgFilter.SORT_NUMBER -> favStreams.sortedWith(compareBy({ if (it.num > 0) it.num else Int.MAX_VALUE }, { it.name.lowercase() }))
                                else -> favStreams
                            }
                            sorted to false
                        }
                        CATEGORY_ALL -> LiveEpgFilter.streamsPage(db, profileId, CATEGORY_ALL, PAGE_SIZE, offset, epgOnly, blocked, sort) to false
                        else -> LiveEpgFilter.streamsPage(db, profileId, cat, PAGE_SIZE, offset, epgOnly, blocked, sort) to false
                    }
                }
            }
            loadingPage = false
            if (_b == null || selectedCategory != cat || filterText != query) return@launch

            val rows = buildRows(streams, isGrouped, reset)
            if (reset) {
                loadedChannels.clear()
                loadedChannels.addAll(streams)
                channelAdapter?.submitRows(rows, nowNextMap(streams), showEpg, favorites)
                if (focusFirst) {
                    b.channels.scrollToPosition(0)
                    val firstPos = channelAdapter?.findFirstStreamPosition() ?: -1
                    if (firstPos >= 0) {
                        b.channels.post {
                            if (_b != null && selectedCategory == cat && filterText == query) {
                                focusChannelPosition(firstPos)
                            }
                        }
                    }
                } else if (scrollToTop) {
                    b.channels.scrollToPosition(0)
                } else if (hadChannelFocus && restoreId.isNotBlank()) {
                    val pos = channelAdapter?.findPositionById(restoreId) ?: -1
                    if (pos >= 0) {
                        b.channels.post {
                            if (_b != null && !b.channels.hasFocus()) {
                                b.channels.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
                            }
                        }
                    }
                }
                if (previewPanelEnabled && streams.isNotEmpty() && loadedChannels.none { it.streamId == previewStreamId }) {
                    updateEpgPanel(streams.first())
                }
            } else {
                loadedChannels.addAll(streams)
                channelAdapter?.appendRows(rows, nowNextMap(loadedChannels))
            }

            nextOffset += streams.size
            hasMorePages = query.isBlank() &&
                (cat == CATEGORY_ALL || (cat != CATEGORY_RECENT && cat != CATEGORY_FAV)) &&
                streams.size >= PAGE_SIZE
        }
    }

    private fun categoryOrder(catId: String): Int =
        categories.indexOfFirst { it.categoryId == catId }.takeIf { it >= 0 } ?: Int.MAX_VALUE

    private fun buildRows(streams: List<LiveStreamEntity>, grouped: Boolean, reset: Boolean): List<LiveRow> {
        if (!grouped) return streams.map { LiveRow.Stream(it) }
        val out = ArrayList<LiveRow>(streams.size + 8)
        var prevCat = if (reset) null else lastGroupedCatId
        for (s in streams) {
            if (s.categoryId != prevCat) {
                val title = categoryNames[s.categoryId] ?: getString(R.string.live_categories)
                val cnt = if (filterText.isBlank()) (categoryCounts[s.categoryId] ?: 0) else 0
                out.add(LiveRow.Header(s.categoryId, title, cnt))
                prevCat = s.categoryId
            }
            out.add(LiveRow.Stream(s))
        }
        lastGroupedCatId = prevCat
        return out
    }

    private fun nowNextMap(list: List<LiveStreamEntity>): Map<String, NowNext> {
        val now = System.currentTimeMillis()
        val byChannel = epgWindow.groupBy { it.channelId }
        val map = HashMap<String, NowNext>()
        for (ch in list) {
            if (ch.epgChannelId.isBlank()) continue
            val progs = byChannel[ch.epgChannelId] ?: continue
            val cur = progs.firstOrNull { it.startUtc <= now && it.endUtc > now }
            val nxt = progs.firstOrNull { it.startUtc > now }
            map[ch.streamId] = NowNext(
                now = cur?.let { Format.clock(it.startUtc) + " " + it.title } ?: "",
                next = nxt?.let { getString(R.string.next_program) + " " + Format.clock(it.startUtc) + " " + it.title } ?: ""
            )
        }
        return map
    }

    private fun refreshEpgMeta() {
        if (_b == null) return
        channelAdapter?.updateMeta(nowNextMap(loadedChannels), showEpg, favorites)
    }

    private fun updateEpgPanel(stream: LiveStreamEntity) {
        if (_b == null) return
        b.previewName.text = stream.name
        if (stream.icon.isBlank()) {
            b.previewLogo.setImageResource(R.drawable.ic_tv)
        } else {
            b.previewLogo.load(stream.icon) {
                crossfade(true)
                error(R.drawable.ic_tv)
            }
        }
        b.previewHint.visibility = View.VISIBLE
        val now = System.currentTimeMillis()
        val progs = if (stream.epgChannelId.isNotBlank()) {
            epgWindow.filter { it.channelId == stream.epgChannelId && it.endUtc > now }.sortedBy { it.startUtc }
        } else emptyList()
        if (progs.isEmpty()) {
            b.previewEpg.text = getString(R.string.no_epg)
            b.previewNext.text = ""
            b.previewLater.text = ""
        } else {
            b.previewEpg.text = "${Format.clock(progs[0].startUtc)} – ${Format.clock(progs[0].endUtc)}   ${progs[0].title}"
            b.previewNext.text = progs.getOrNull(1)?.let { "${Format.clock(it.startUtc)}   ${it.title}" } ?: ""
            b.previewLater.text = progs.drop(2).take(2).joinToString("\n") { "${Format.clock(it.startUtc)}   ${it.title}" }
        }
        updateFavButtonState(stream.streamId)
    }

    private fun updateFavButtonState(streamId: String = previewStreamId) {
        if (_b == null) return
        val isFav = favorites.contains(streamId)
        b.btnFavChannel.setImageResource(if (isFav) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        b.btnFavChannel.setColorFilter(
            androidx.core.content.ContextCompat.getColor(
                requireContext(),
                if (isFav) R.color.favRed else R.color.white
            )
        )
    }

    private fun previewChannel(stream: LiveStreamEntity) {
        if (!previewPanelEnabled) return
        if (stream.streamId == previewStreamId) return
        previewStreamId = stream.streamId
        updateEpgPanel(stream)
        previewJob?.cancel()
        if (stream.drmType.isNotBlank() && stream.drmKey.isNotBlank()) return
        previewJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(500)
            val resolved = withContext(Dispatchers.IO) {
                val profile = db.profileDao().byId(profileId) ?: return@withContext null
                val url = try {
                    repo.resolvePlayUrl(profile, "live", stream.streamId, stream.url).orEmpty()
                } catch (_: Exception) {
                    ""
                }
                if (url.isBlank()) return@withContext null
                val ua = stream.userAgent.ifBlank { profile.userAgent.ifBlank { prefs.userAgent } }
                val headers = LinkedHashMap<String, String>()
                if (profile.type == "stalker") headers.putAll(repo.stalkerStreamHeaders(profile))
                if (stream.referer.isNotBlank()) headers["Referer"] = stream.referer
                Triple(url, ua, headers)
            } ?: return@launch
            val (url, ua, headers) = resolved
            if (previewStreamId != stream.streamId) return@launch
            try {
                val p = ensurePreviewPlayer() ?: return@launch
                val ds = androidx.media3.datasource.DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
                if (ua.isNotBlank()) ds.setUserAgent(ua)
                if (headers.isNotEmpty()) ds.setDefaultRequestProperties(headers)
                p.setMediaSource(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(ds).createMediaSource(MediaItem.fromUri(url)))
                p.prepare()
                p.playWhenReady = true
            } catch (_: Exception) {
                // Preview failures are non fatal.
            }
        }
    }

    private fun openRandomChannel() {
        val ctx = context ?: return
        val cat = selectedCategory
        val useAll = cat == CATEGORY_ALL || (!previewPanelEnabled && !showingChannelsOnPhone)
        val startPortrait = !previewPanelEnabled
        viewLifecycleOwner.lifecycleScope.launch {
            val epgOnly = prefs.hideLiveWithoutEpg
            val blocked = blockedLiveArg()
            val stream = withContext(Dispatchers.IO) {
                when {
                    !useAll && cat == CATEGORY_FAV && favorites.isNotEmpty() -> {
                        val id = favorites.random()
                        db.liveDao().byStreamId(profileId, id)
                    }
                    !useAll && cat == CATEGORY_RECENT && recentChannels.isNotEmpty() -> recentChannels.random()
                    !useAll && !cat.isNullOrBlank() ->
                        LiveEpgFilter.randomStreamInCategory(db, profileId, cat, epgOnly, blocked)
                            ?: LiveEpgFilter.randomStream(db, profileId, epgOnly, blocked)
                    else -> LiveEpgFilter.randomStream(db, profileId, epgOnly, blocked)
                }
            }
            if (stream != null) {
                releasePreviewPlayer()
                Nav.playLive(
                    ctx,
                    profileId,
                    stream,
                    randomMode = true,
                    randomScopeAll = useAll,
                    startPortrait = startPortrait
                )
            } else {
                ToastHelper.show(ctx, getString(R.string.error_no_content))
            }
        }
    }

    private fun toggleFavorite(stream: LiveStreamEntity) {
        viewLifecycleOwner.lifecycleScope.launch {
            val exists = db.favoriteDao().isFavorite(profileId, "live", stream.streamId) > 0
            if (exists) {
                db.favoriteDao().delete(profileId, "live", stream.streamId)
                ToastHelper.show(requireContext(), getString(R.string.removed_from_favorites))
            } else {
                db.favoriteDao().insert(
                    FavoriteEntity(
                        profileId = profileId,
                        kind = "live",
                        streamId = stream.streamId,
                        name = stream.name,
                        icon = stream.icon,
                        categoryId = stream.categoryId
                    )
                )
                ToastHelper.show(requireContext(), getString(R.string.added_to_favorites))
            }
        }
    }

    private fun releasePreviewPlayer() {
        previewJob?.cancel()
        previewJob = null
        previewPlayer?.let {
            it.playWhenReady = false
            it.stop()
            it.clearMediaItems()
            it.release()
        }
        previewPlayer = null
        _b?.previewPlayer?.player = null
    }

    override fun onResume() {
        super.onResume()
        val sig = ParentalFilter.signature(prefs)
        if (sig != lastParentalSig) {
            lastParentalSig = sig
            selectedCategory = null
            viewLifecycleOwner.lifecycleScope.launch {
                val rawFavs = withContext(Dispatchers.IO) { db.favoriteDao().list(profileId, "live") }
                favorites = withContext(Dispatchers.IO) {
                    ParentalFilter.filterFavorites(db, profileId, prefs, rawFavs).map { it.streamId }.toSet()
                }
                val rawRecents = withContext(Dispatchers.IO) { db.recentLiveDao().list(profileId, 40) }
                recentChannels = withContext(Dispatchers.IO) {
                    ParentalFilter.filterRecentLive(db, profileId, prefs, rawRecents)
                        .mapNotNull { r -> db.liveDao().byStreamId(profileId, r.streamId) }
                }
                refreshCounts()
                ensureDefaultCategory()
                bindCategories()
                loadChannels(reset = true, scrollToTop = true)
            }
        }
    }

    override fun onPause() {
        releasePreviewPlayer()
        super.onPause()
    }

    override fun onDestroyView() {
        loadChannelsJob?.cancel()
        releasePreviewPlayer()
        super.onDestroyView()
        _b = null
    }

    companion object {
        private const val PAGE_SIZE = 120
        const val CATEGORY_ALL = ""
        const val CATEGORY_RECENT = "__recent"
        const val CATEGORY_FAV = "__fav"
    }
}
