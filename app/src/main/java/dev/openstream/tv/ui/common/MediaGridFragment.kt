package dev.openstream.tv.ui.common

import android.os.Bundle
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.databinding.FragmentGridBinding
import dev.openstream.tv.databinding.ItemCategoryListRowBinding
import dev.openstream.tv.databinding.ItemMediaCategoryRowBinding
import dev.openstream.tv.databinding.ViewMediaHeaderBinding
import dev.openstream.tv.ui.Nav
import dev.openstream.tv.ui.adapters.ChipAdapter
import dev.openstream.tv.ui.adapters.FeaturedSliderAdapter
import dev.openstream.tv.ui.adapters.PosterAdapter
import dev.openstream.tv.ui.adapters.PosterItem
import dev.openstream.tv.util.ParentalFilter
import dev.openstream.tv.util.isCategoryRestricted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Movies and Series browser modelled after IPTV Smarters Pro 2.1.5:
 *  - Uses a single recycling [RecyclerView] via [ConcatAdapter] (never nested inside NestedScrollView),
 *    so libraries with tens of thousands of titles stay fast and memory-bounded.
 *  - In "All categories" mode, renders Smarters-style horizontal category rows loaded lazily with
 *    `LIMIT 15` per row (and a Favorites row when present).
 *  - Selecting any category switches to a paginated SQL vertical grid (`LIMIT 60` per page).
 */
open class MediaGridFragment(private val kind: String) : Fragment() {

    private var _b: FragmentGridBinding? = null
    private val b get() = _b!!
    protected val prefs by lazy { requireContext().container.prefs }
    protected val db by lazy { requireContext().container.db }
    protected val repo by lazy { requireContext().container.repo }
    protected var profileId: Long = 0L
    private var activeProfile: ProfileEntity? = null
    private val isStalkerProfile: Boolean get() = activeProfile?.type == "stalker"

    private var categories: List<Pair<String, String>> = emptyList()
    private var categoryCounts: Map<String, Int> = emptyMap()
    private var totalCount: Int = 0
    private var favIds: Set<String> = emptySet()
    private var selectedCategory: String = ""
    private var searchQuery: String = ""
    private var currentSort: String = "name"
    private var listMode: Boolean = false
    private var spanCount: Int = 4

    private var headerAdapter: MediaHeaderAdapter? = null
    private var categoryRowsAdapter: CategoryRowsAdapter? = null
    private var categoryListAdapter: CategoryListAdapter? = null
    private var posterAdapter: PosterAdapter? = null
    private var chipAdapter: ChipAdapter? = null
    private var sliderAdapter: FeaturedSliderAdapter? = null
    private val rowPool = RecyclerView.RecycledViewPool()
    private val rowCache = LruCache<String, List<PosterItem>>(40)

    private var loadJob: Job? = null
    private var backdropJob: Job? = null
    private var currentBackdropUrl: String = ""
    private var loadingPage = false
    private var hasMorePages = false
    private var nextOffset = 0
    private var selectedCategoryTotal = 0
    private var remoteNextPage = 1
    private var remoteHasMore = false
    private var remoteTotalCount = 0
    private var remotePageSize = 14
    private val remoteSeenIds = HashSet<String>()
    private val rowFetchSemaphore = Semaphore(2)
    private val rowRemoteAttempted = HashSet<String>()
    private var hasLoadedOnce = false
    private var bodyMode = MODE_ROWS
    private var lastParentalSig: String = ""
    private var allRawCategories: List<Triple<String, String, Boolean>> = emptyList()

    private data class RowEntry(val categoryId: String, val title: String, val count: Int)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentGridBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        profileId = prefs.activeProfileId
        lastParentalSig = ParentalFilter.signature(prefs)
        currentSort = if (kind == "movie") prefs.movieSort else prefs.seriesSort
        listMode = if (kind == "movie") prefs.movieListMode else prefs.seriesListMode
        spanCount = computeSpanCount()

        sliderAdapter = FeaturedSliderAdapter(
            onClick = { item -> Nav.details(requireContext(), kind, item.id) },
            onFocus = { item -> scheduleBackdrop(item.poster) }
        )

        chipAdapter = ChipAdapter(listOf(getString(R.string.filter_all)), 0) { idx ->
            val nextCat = if (idx == 0) "" else categories.getOrNull(idx - 1)?.first ?: ""
            selectCategory(nextCat, scrollChips = false)
        }

        headerAdapter = MediaHeaderAdapter(
            sliderAdapter = sliderAdapter!!,
            chipAdapter = chipAdapter!!,
            onSearch = { openSearchDialog() },
            onClearSearch = { clearSearch() },
            onToggleView = { toggleListMode() },
            onCycleSort = { cycleSort() },
            onManageCategories = {
                (activity as? androidx.appcompat.app.AppCompatActivity)?.let { act ->
                    CategoryManagerDialog.show(act, db, profileId, kind)
                }
            }
        )
        headerAdapter?.setListMode(listMode)

        categoryRowsAdapter = CategoryRowsAdapter(
            pool = rowPool,
            loadRow = { entry, onLoaded -> loadRowItems(entry, onLoaded) },
            onMore = { entry -> selectCategory(entry.categoryId, scrollChips = true) },
            onItemClick = { item -> Nav.details(requireContext(), kind, item.id) },
            onItemLongClick = { item -> toggleFavorite(item) },
            onItemFocus = { item -> scheduleBackdrop(item.poster) }
        )

        categoryListAdapter = CategoryListAdapter { entry ->
            selectCategory(entry.categoryId, scrollChips = true)
        }

        posterAdapter = PosterAdapter(
            onClick = { item -> Nav.details(requireContext(), kind, item.id) },
            onLongClick = { item -> toggleFavorite(item) },
            onFocus = { item -> scheduleBackdrop(item.poster) },
            gridMode = true
        )

        val lm = GridLayoutManager(requireContext(), spanCount).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    if (position == 0) return spanCount
                    return if (bodyMode == MODE_GRID) 1 else spanCount
                }
            }
        }
        b.grid.layoutManager = lm
        b.grid.setItemViewCacheSize(6)
        val sidePad = (16 * resources.displayMetrics.density).toInt()
        b.grid.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                val pos = parent.getChildAdapterPosition(view)
                if (bodyMode != MODE_GRID || pos <= 0) return
                val col = (pos - 1) % spanCount
                if (col == 0) outRect.left = sidePad
                if (col == spanCount - 1) outRect.right = sidePad
            }
        })
        b.grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || bodyMode != MODE_GRID || loadingPage || !hasMorePages) return
                val layout = recyclerView.layoutManager as? GridLayoutManager ?: return
                val lastVisible = layout.findLastVisibleItemPosition()
                val total = layout.itemCount
                if (lastVisible >= total - 18) {
                    loadNextGridPage()
                }
            }
        })
        attachAdapter(if (listMode) MODE_LIST else MODE_ROWS)
        headerAdapter?.setSortLabel(getString(R.string.sort_label, sortLabel(currentSort)))

        observeCategories()
    }

    private fun attachAdapter(mode: Int) {
        bodyMode = mode
        val body: RecyclerView.Adapter<*> = when (mode) {
            MODE_GRID -> posterAdapter!!
            MODE_LIST -> categoryListAdapter!!
            else -> categoryRowsAdapter!!
        }
        b.grid.adapter = ConcatAdapter(headerAdapter!!, body)
    }

    private fun computeSpanCount(): Int {
        val w = resources.configuration.screenWidthDp
        return ((w - 40) / 142).coerceAtLeast(2)
    }

    private fun scheduleBackdrop(url: String) {
        if (_b == null || url.isBlank() || url == currentBackdropUrl) return
        backdropJob?.cancel()
        backdropJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(120)
            if (_b == null || url == currentBackdropUrl) return@launch
            currentBackdropUrl = url
            b.backdropBg.load(url) { crossfade(true) }
        }
    }

    private fun observeCategories() {
        viewLifecycleOwner.lifecycleScope.launch {
            if (kind == "movie") {
                db.movieDao().observeCategories(profileId).collect { list ->
                    onCategories(list.filterNot { it.hidden }.map { Triple(it.categoryId, it.name, it.restricted) })
                }
            } else {
                db.seriesDao().observeCategories(profileId).collect { list ->
                    onCategories(list.filterNot { it.hidden }.map { Triple(it.categoryId, it.name, it.restricted) })
                }
            }
        }
    }

    private fun onCategories(list: List<Triple<String, String, Boolean>>) {
        if (_b == null) return
        allRawCategories = list
        val parentalOn = ParentalFilter.isActive(prefs)
        categories = list.filter { !parentalOn || !prefs.isCategoryRestricted(kind, it.first, it.third) }
            .map { it.first to it.second }
        val labels = ArrayList<String>(categories.size + 1)
        labels.add(getString(R.string.filter_all))
        categories.forEach { labels.add(it.second) }
        var selIdx = if (selectedCategory.isEmpty()) 0 else categories.indexOfFirst { it.first == selectedCategory } + 1
        if (selIdx <= 0 && selectedCategory.isNotEmpty() && selectedCategory != CATEGORY_FAV) {
            selectedCategory = ""
            selIdx = 0
        }
        chipAdapter?.submit(labels, selIdx.coerceAtLeast(0))
        reload()
    }

    private fun selectCategory(catId: String, scrollChips: Boolean) {
        if (selectedCategory == catId && searchQuery.isEmpty() && hasLoadedOnce) return
        selectedCategory = catId
        searchQuery = ""
        headerAdapter?.setSearchChip("")
        val idx = when {
            catId.isEmpty() -> 0
            else -> (categories.indexOfFirst { it.first == catId } + 1).coerceAtLeast(0)
        }
        chipAdapter?.setSelected(idx)
        if (scrollChips) headerAdapter?.scrollChipsTo(idx)
        b.grid.scrollToPosition(0)
        reload()
    }

    private fun toggleListMode() {
        listMode = !listMode
        if (kind == "movie") prefs.movieListMode = listMode else prefs.seriesListMode = listMode
        headerAdapter?.setListMode(listMode)
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            headerAdapter?.setSearchChip("")
        }
        // Always return to categories overview when switching between picture and list views.
        selectedCategory = ""
        chipAdapter?.setSelected(0)
        b.grid.scrollToPosition(0)
        reload()
    }

    private fun openSearchDialog() {
        Dialogs.input(
            requireContext(),
            getString(R.string.tab_search),
            getString(R.string.media_search_hint),
            searchQuery,
            searchAction = true
        ) { q ->
            searchQuery = q.trim()
            headerAdapter?.setSearchChip(
                if (searchQuery.isEmpty()) "" else getString(R.string.media_search_clear, searchQuery)
            )
            b.grid.scrollToPosition(0)
            reload()
        }
    }

    private fun clearSearch() {
        if (searchQuery.isEmpty()) return
        searchQuery = ""
        headerAdapter?.setSearchChip("")
        b.grid.scrollToPosition(0)
        reload()
    }

    private fun sortOptions(): List<String> = listOf("name", "rating", "added")

    private fun sortLabel(key: String): String = when (key) {
        "rating" -> getString(R.string.sort_rating)
        "added" -> getString(R.string.sort_added)
        else -> getString(R.string.sort_name)
    }

    private fun cycleSort() {
        val opts = sortOptions()
        val next = opts[(opts.indexOf(currentSort).coerceAtLeast(0) + 1) % opts.size]
        applySort(next)
    }

    private fun applySort(next: String) {
        currentSort = next
        if (kind == "movie") prefs.movieSort = next else prefs.seriesSort = next
        rowCache.evictAll()
        headerAdapter?.setSortLabel(getString(R.string.sort_label, sortLabel(next)))
        reload()
    }

    fun reload() {
        if (_b == null) return
        loadJob?.cancel()
        val cat = selectedCategory
        val sort = currentSort
        hasLoadedOnce = true
        loadingPage = false
        hasMorePages = false
        nextOffset = 0
        b.loading.visibility = View.VISIBLE
        b.empty.visibility = View.GONE

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val blocked = if (ParentalFilter.isActive(prefs)) ParentalFilter.sqlBlockedArg(prefs, kind) else null
            val snapshot = withContext(Dispatchers.IO) {
                val prof = db.profileDao().byId(profileId)
                val rawFavs = db.favoriteDao().list(profileId, kind)
                val favs = ParentalFilter.filterFavorites(db, profileId, prefs, rawFavs).map { it.streamId }.toSet()
                val countsRaw = if (kind == "movie") {
                    if (blocked != null) db.movieDao().categoryCountsFiltered(profileId, blocked)
                    else db.movieDao().categoryCounts(profileId)
                } else {
                    if (blocked != null) db.seriesDao().categoryCountsFiltered(profileId, blocked)
                    else db.seriesDao().categoryCounts(profileId)
                }
                val counts = countsRaw.associate { it.categoryId to it.cnt }
                val total = counts.values.sum()
                val featured = fetchFeatured(favs, blocked)
                listOf(prof, favs, counts, total, featured)
            }
            if (_b == null) return@launch
            activeProfile = snapshot[0] as? ProfileEntity
            @Suppress("UNCHECKED_CAST")
            favIds = snapshot[1] as Set<String>
            @Suppress("UNCHECKED_CAST")
            categoryCounts = snapshot[2] as Map<String, Int>
            totalCount = snapshot[3] as Int
            @Suppress("UNCHECKED_CAST")
            val featured = snapshot[4] as List<PosterItem>

            headerAdapter?.setListMode(listMode)
            headerAdapter?.setFeaturedVisible(!listMode && searchQuery.isEmpty() && featured.isNotEmpty())
            sliderAdapter?.submit(if (listMode) emptyList() else featured)
            if (!listMode) featured.firstOrNull()?.poster?.let { scheduleBackdrop(it) }

            if (searchQuery.isNotEmpty()) {
                val q = searchQuery
                val blocked = if (ParentalFilter.isActive(prefs)) ParentalFilter.sqlBlockedArg(prefs, kind) else null
                if (bodyMode != MODE_GRID) attachAdapter(MODE_GRID)
                val results = withContext(Dispatchers.IO) { searchLocal(q, blocked) }
                if (_b == null || searchQuery != q) return@launch
                posterAdapter?.submit(results)
                hasMorePages = false
                b.loading.visibility = View.GONE
                b.empty.visibility = if (results.isEmpty() && !(isStalkerProfile && q.length >= 2)) View.VISIBLE else View.GONE
                headerAdapter?.setCountText(formatCount(results.size))

                val prof = activeProfile
                if (prof != null && prof.type == "stalker" && q.length >= 2) {
                    val fetched = runCatching { repo.searchAndCacheStalker(prof, kind, q) }.getOrDefault(0)
                    if (_b == null || searchQuery != q) return@launch
                    if (fetched > 0) {
                        val merged = withContext(Dispatchers.IO) { searchLocal(q, blocked) }
                        if (_b == null || searchQuery != q) return@launch
                        posterAdapter?.submit(merged)
                        headerAdapter?.setCountText(formatCount(merged.size))
                        b.empty.visibility = if (merged.isEmpty()) View.VISIBLE else View.GONE
                    } else if (results.isEmpty()) {
                        b.empty.visibility = View.VISIBLE
                    }
                }
            } else if (cat.isEmpty()) {
                val targetMode = if (listMode) MODE_LIST else MODE_ROWS
                if (bodyMode != targetMode) attachAdapter(targetMode)
                val rows = ArrayList<RowEntry>()
                if (favIds.isNotEmpty()) {
                    rows.add(RowEntry(CATEGORY_FAV, getString(R.string.category_favorites), favIds.size))
                }
                categories.forEach { (id, name) ->
                    val cnt = categoryCounts[id] ?: 0
                    if (cnt > 0 || isStalkerProfile) rows.add(RowEntry(id, name, cnt))
                }
                if (rows.isEmpty() && totalCount > 0) {
                    rows.add(RowEntry(CATEGORY_UNCATEGORIZED, getString(R.string.filter_all), totalCount))
                }
                if (listMode) {
                    categoryListAdapter?.submit(rows)
                } else {
                    categoryRowsAdapter?.submit(rows, sort)
                }
                b.loading.visibility = View.GONE
                b.empty.visibility = if (rows.isEmpty() && totalCount == 0) View.VISIBLE else View.GONE
                headerAdapter?.setCountText(if (isStalkerProfile && totalCount == 0 && rows.isNotEmpty()) "" else formatCount(totalCount))
            } else {
                if (bodyMode != MODE_GRID) attachAdapter(MODE_GRID)
                posterAdapter?.submit(emptyList())
                remoteNextPage = 1
                remoteHasMore = isStalkerProfile && cat != CATEGORY_FAV
                remoteTotalCount = 0
                remoteSeenIds.clear()
                val blocked = if (ParentalFilter.isActive(prefs)) ParentalFilter.sqlBlockedArg(prefs, kind) else null
                selectedCategoryTotal = if (cat == CATEGORY_FAV) favIds.size else withContext(Dispatchers.IO) {
                    val sqlCat = if (cat == CATEGORY_UNCATEGORIZED) "" else cat
                    if (kind == "movie") {
                        if (blocked != null) db.movieDao().countInCategoryFiltered(profileId, sqlCat, blocked)
                        else db.movieDao().countInCategory(profileId, sqlCat)
                    } else {
                        if (blocked != null) db.seriesDao().countInCategoryFiltered(profileId, sqlCat, blocked)
                        else db.seriesDao().countInCategory(profileId, sqlCat)
                    }
                }
                headerAdapter?.setCountText(if (isStalkerProfile && cat != CATEGORY_FAV && selectedCategoryTotal == 0) "" else formatCount(selectedCategoryTotal))
                hasMorePages = selectedCategoryTotal > 0 || remoteHasMore
                loadNextGridPage(initial = true)
            }
        }
    }

    private suspend fun searchLocal(q: String, blocked: List<String>?): List<PosterItem> {
        return if (kind == "movie") {
            val list = if (blocked != null) db.movieDao().searchFiltered(profileId, q, blocked)
            else db.movieDao().search(profileId, q)
            list.map { m ->
                PosterItem("movie", m.streamId, m.name, "", m.icon, m.rating, 0, favIds.contains(m.streamId))
            }
        } else {
            val list = if (blocked != null) db.seriesDao().searchFiltered(profileId, q, blocked)
            else db.seriesDao().search(profileId, q)
            list.map { s ->
                PosterItem("series", s.seriesId, s.name, s.genre, s.cover, s.rating, 0, favIds.contains(s.seriesId))
            }
        }
    }

    private fun loadNextGridPage(initial: Boolean = false) {
        if (loadingPage || (!hasMorePages && !initial)) return
        val cat = selectedCategory
        val sort = currentSort
        val offset = nextOffset
        loadingPage = true
        viewLifecycleOwner.lifecycleScope.launch {
            val page = withContext(Dispatchers.IO) {
                if (cat == CATEGORY_FAV) {
                    fetchFavoriteItems(favIds, PAGE_SIZE, offset)
                } else {
                    val sqlCat = if (cat == CATEGORY_UNCATEGORIZED) "" else cat
                    fetchPage(sqlCat, sort, PAGE_SIZE, offset, favIds)
                }
            }
            if (_b == null || selectedCategory != cat || currentSort != sort) {
                loadingPage = false
                return@launch
            }

            val dedupedLocal = page.filter { remoteSeenIds.add(it.id) }
            if (initial) {
                posterAdapter?.submit(dedupedLocal)
                if (dedupedLocal.isNotEmpty()) b.loading.visibility = View.GONE
            } else if (dedupedLocal.isNotEmpty()) {
                posterAdapter?.append(dedupedLocal)
            }
            nextOffset += page.size
            val localHasMore = page.size >= PAGE_SIZE && nextOffset < selectedCategoryTotal

            val prof = activeProfile
            val shouldFetchRemote = prof != null && prof.type == "stalker" &&
                cat != CATEGORY_FAV && cat != CATEGORY_UNCATEGORIZED && remoteHasMore &&
                ((initial && dedupedLocal.size < STALKER_GRID_PREFILL) || (!initial && !localHasMore))

            if (shouldFetchRemote) {
                var loops = 0
                val maxLoops = if (initial) 2 else 1
                while (remoteHasMore && loops < maxLoops && (_b != null && selectedCategory == cat && currentSort == sort)) {
                    loops++
                    val reqPage = remoteNextPage
                    val remote = runCatching {
                        repo.fetchAndCacheStalkerPage(prof, kind, cat, page = reqPage, sort = sort)
                    }.getOrNull()
                    if (_b == null || selectedCategory != cat || currentSort != sort) {
                        loadingPage = false
                        return@launch
                    }
                    if (remote == null || remote.rawCount == 0) {
                        remoteHasMore = false
                        break
                    }
                    remoteNextPage = reqPage + 1
                    if (remote.maxPageItems > 0) remotePageSize = remote.maxPageItems
                    if (remote.totalItems > 0) {
                        remoteTotalCount = remote.totalItems
                        headerAdapter?.setCountText(formatCount(remoteTotalCount))
                    }
                    if (remote.rawCount < remotePageSize || (remoteTotalCount > 0 && reqPage * remotePageSize >= remoteTotalCount)) {
                        remoteHasMore = false
                    }
                    val blocked = if (ParentalFilter.isActive(prefs)) ParentalFilter.sqlBlockedArg(prefs, kind) else null
                    val fetchedItems = withContext(Dispatchers.IO) { fetchByIds(remote.itemIds, favIds, blocked) }
                    val newItems = fetchedItems.filter { remoteSeenIds.add(it.id) }
                    if (newItems.isNotEmpty()) {
                        posterAdapter?.append(newItems)
                        b.loading.visibility = View.GONE
                        b.empty.visibility = View.GONE
                    } else if (remote.itemIds.isNotEmpty() && reqPage > 1) {
                        // Server repeated the same page -> stop paging to prevent loops.
                        remoteHasMore = false
                        break
                    }
                    if ((posterAdapter?.itemCount ?: 0) >= STALKER_GRID_PREFILL) break
                }
            }

            loadingPage = false
            if (_b == null || selectedCategory != cat || currentSort != sort) return@launch
            b.loading.visibility = View.GONE
            b.empty.visibility = if ((posterAdapter?.itemCount ?: 0) == 0) View.VISIBLE else View.GONE
            hasMorePages = localHasMore || remoteHasMore
        }
    }

    private suspend fun fetchByIds(ids: List<String>, favs: Set<String>, blocked: List<String>?): List<PosterItem> {
        if (ids.isEmpty()) return emptyList()
        val blockedSet = blocked?.toSet().orEmpty()
        val parentalOn = blocked != null
        return if (kind == "movie") {
            val map = db.movieDao().byStreamIds(profileId, ids).associateBy { it.streamId }
            ids.mapNotNull { id ->
                val m = map[id] ?: return@mapNotNull null
                if (parentalOn && (m.isAdult || m.categoryId in blockedSet)) return@mapNotNull null
                PosterItem("movie", m.streamId, m.name, "", m.icon, m.rating, 0, favs.contains(m.streamId))
            }
        } else {
            val map = db.seriesDao().bySeriesIds(profileId, ids).associateBy { it.seriesId }
            ids.mapNotNull { id ->
                val s = map[id] ?: return@mapNotNull null
                if (parentalOn && (s.isAdult || s.categoryId in blockedSet)) return@mapNotNull null
                PosterItem("series", s.seriesId, s.name, s.genre, s.cover, s.rating, 0, favs.contains(s.seriesId))
            }
        }
    }

    private fun loadRowItems(entry: RowEntry, onLoaded: (List<PosterItem>) -> Unit) {
        val sort = currentSort
        val key = "$profileId:$sort:${entry.categoryId}"
        val cached = rowCache.get(key)
        if (cached != null) {
            onLoaded(cached)
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) {
                when (entry.categoryId) {
                    CATEGORY_FAV -> fetchFavoriteItems(favIds, ROW_LIMIT, 0)
                    CATEGORY_UNCATEGORIZED -> fetchPage("", sort, ROW_LIMIT, 0, favIds)
                    else -> fetchPage(entry.categoryId, sort, ROW_LIMIT, 0, favIds)
                }
            }
            if (_b == null || currentSort != sort) return@launch
            if (items.isNotEmpty()) {
                rowCache.put(key, items)
                onLoaded(items)
                return@launch
            }
            val prof = activeProfile
            if (prof != null && prof.type == "stalker" &&
                entry.categoryId != CATEGORY_FAV && entry.categoryId != CATEGORY_UNCATEGORIZED &&
                rowRemoteAttempted.add(entry.categoryId)
            ) {
                delay(150)
                if (_b == null || currentSort != sort) return@launch
                val remoteItems = rowFetchSemaphore.withPermit {
                    if (_b == null || currentSort != sort) return@withPermit emptyList()
                    runCatching {
                        repo.fetchAndCacheStalkerPage(prof, kind, entry.categoryId, page = 1, sort = sort)
                    }.getOrNull() ?: return@withPermit emptyList()
                    withContext(Dispatchers.IO) { fetchPage(entry.categoryId, sort, ROW_LIMIT, 0, favIds) }
                }
                if (_b == null || currentSort != sort) return@launch
                if (remoteItems.isNotEmpty()) {
                    rowCache.put(key, remoteItems)
                    onLoaded(remoteItems)
                }
            }
        }
    }

    private suspend fun fetchFeatured(favs: Set<String>, blocked: List<String>?): List<PosterItem> {
        return if (kind == "movie") {
            val list = if (blocked != null) db.movieDao().topFeaturedFiltered(profileId, 8, blocked)
            else db.movieDao().topFeatured(profileId, 8)
            list.map { m ->
                PosterItem("movie", m.streamId, m.name, "", m.icon, m.rating, 0, favs.contains(m.streamId))
            }
        } else {
            val list = if (blocked != null) db.seriesDao().topFeaturedFiltered(profileId, 8, blocked)
            else db.seriesDao().topFeatured(profileId, 8)
            list.map { s ->
                PosterItem("series", s.seriesId, s.name, s.plot.ifBlank { s.genre }, s.backdrop.ifBlank { s.cover }, s.rating, 0, favs.contains(s.seriesId))
            }
        }
    }

    private suspend fun fetchPage(categoryId: String, sort: String, limit: Int, offset: Int, favs: Set<String>): List<PosterItem> {
        val blocked = if (ParentalFilter.isActive(prefs)) ParentalFilter.sqlBlockedArg(prefs, kind) else null
        return if (kind == "movie") {
            val list = if (blocked != null) when (sort) {
                "rating" -> db.movieDao().pageByRatingFiltered(profileId, categoryId, limit, offset, blocked)
                "added" -> db.movieDao().pageByAddedFiltered(profileId, categoryId, limit, offset, blocked)
                else -> db.movieDao().pageByNameFiltered(profileId, categoryId, limit, offset, blocked)
            } else when (sort) {
                "rating" -> db.movieDao().pageByRating(profileId, categoryId, limit, offset)
                "added" -> db.movieDao().pageByAdded(profileId, categoryId, limit, offset)
                else -> db.movieDao().pageByName(profileId, categoryId, limit, offset)
            }
            list.map { m ->
                PosterItem("movie", m.streamId, m.name, "", m.icon, m.rating, 0, favs.contains(m.streamId))
            }
        } else {
            val list = if (blocked != null) when (sort) {
                "rating" -> db.seriesDao().pageByRatingFiltered(profileId, categoryId, limit, offset, blocked)
                "added" -> db.seriesDao().pageByAddedFiltered(profileId, categoryId, limit, offset, blocked)
                else -> db.seriesDao().pageByNameFiltered(profileId, categoryId, limit, offset, blocked)
            } else when (sort) {
                "rating" -> db.seriesDao().pageByRating(profileId, categoryId, limit, offset)
                "added" -> db.seriesDao().pageByAdded(profileId, categoryId, limit, offset)
                else -> db.seriesDao().pageByName(profileId, categoryId, limit, offset)
            }
            list.map { s ->
                PosterItem("series", s.seriesId, s.name, s.genre, s.cover, s.rating, 0, favs.contains(s.seriesId))
            }
        }
    }

    private suspend fun fetchFavoriteItems(favs: Set<String>, limit: Int, offset: Int): List<PosterItem> {
        val ids = favs.toList().drop(offset).take(limit)
        if (ids.isEmpty()) return emptyList()
        return if (kind == "movie") {
            ids.mapNotNull { id -> db.movieDao().byStreamId(profileId, id) }.map { m ->
                PosterItem("movie", m.streamId, m.name, "", m.icon, m.rating, 0, true)
            }
        } else {
            ids.mapNotNull { id -> db.seriesDao().bySeriesId(profileId, id) }.map { s ->
                PosterItem("series", s.seriesId, s.name, s.genre, s.cover, s.rating, 0, true)
            }
        }
    }

    private fun formatCount(n: Int): String =
        if (kind == "movie") getString(R.string.movies_count, n) else getString(R.string.series_count, n)

    private fun toggleFavorite(item: PosterItem) {
        viewLifecycleOwner.lifecycleScope.launch {
            val exists = db.favoriteDao().isFavorite(profileId, kind, item.id) > 0
            if (exists) {
                db.favoriteDao().delete(profileId, kind, item.id)
                ToastHelper.show(requireContext(), getString(R.string.removed_from_favorites))
            } else {
                db.favoriteDao().insert(
                    FavoriteEntity(profileId = profileId, kind = kind, streamId = item.id, name = item.title, icon = item.poster)
                )
                ToastHelper.show(requireContext(), getString(R.string.added_to_favorites))
            }
            rowCache.evictAll()
            reload()
        }
    }

    override fun onResume() {
        super.onResume()
        if (_b != null && hasLoadedOnce) {
            val active = prefs.activeProfileId
            val sig = ParentalFilter.signature(prefs)
            if (active != profileId || sig != lastParentalSig) {
                if (active != profileId) {
                    rowRemoteAttempted.clear()
                    activeProfile = null
                }
                profileId = active
                lastParentalSig = sig
                rowCache.evictAll()
                onCategories(allRawCategories)
            } else {
                viewLifecycleOwner.lifecycleScope.launch {
                    val latestFavs = withContext(Dispatchers.IO) {
                        ParentalFilter.filterFavorites(db, profileId, prefs, db.favoriteDao().list(profileId, kind))
                            .map { it.streamId }.toSet()
                    }
                    if (latestFavs != favIds) {
                        rowCache.evictAll()
                        reload()
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        backdropJob?.cancel()
        super.onDestroyView()
        _b = null
    }

    // -----------------------------------------------------------------------
    // Single-item header adapter (featured slider + chips + count/sort)
    // -----------------------------------------------------------------------

    private class MediaHeaderAdapter(
        private val sliderAdapter: FeaturedSliderAdapter,
        private val chipAdapter: ChipAdapter,
        private val onSearch: () -> Unit,
        private val onClearSearch: () -> Unit,
        private val onToggleView: () -> Unit,
        private val onCycleSort: () -> Unit,
        private val onManageCategories: () -> Unit
    ) : RecyclerView.Adapter<MediaHeaderAdapter.VH>() {

        private var bound: ViewMediaHeaderBinding? = null
        private var countText: String = ""
        private var sortText: String = ""
        private var searchChipText: String = ""
        private var showFeatured: Boolean = false
        private var isListMode: Boolean = false

        class VH(val binding: ViewMediaHeaderBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ViewMediaHeaderBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            b.featuredSlider.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false)
            b.featuredSlider.adapter = sliderAdapter
            b.categories.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false)
            b.categories.adapter = chipAdapter
            b.btnMediaSearch.setOnClickListener { onSearch() }
            b.searchClearChip.setOnClickListener { onClearSearch() }
            b.btnToggleMediaView.setOnClickListener { onToggleView() }
            b.btnManageCategories.setOnClickListener { onManageCategories() }
            b.sortBtn.setOnClickListener { onCycleSort() }
            bound = b
            applyLayoutState(b)
            return VH(b)
        }

        override fun getItemCount(): Int = 1

        override fun onBindViewHolder(holder: VH, position: Int) {
            bound = holder.binding
            holder.binding.count.text = countText
            holder.binding.sortBtn.text = sortText
            applyLayoutState(holder.binding)
        }

        private fun applyLayoutState(b: ViewMediaHeaderBinding) {
            val d = b.root.resources.displayMetrics.density
            b.featuredSlider.visibility = if (showFeatured && !isListMode) View.VISIBLE else View.GONE
            b.btnToggleMediaView.setImageResource(if (isListMode) R.drawable.ic_grid else R.drawable.ic_list)
            b.quickActionsRail.orientation = if (isListMode) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            val gap = (8 * d).toInt()
            (b.btnToggleMediaView.layoutParams as? LinearLayout.LayoutParams)?.apply {
                topMargin = if (isListMode) 0 else gap
                marginStart = if (isListMode) gap else 0
                b.btnToggleMediaView.layoutParams = this
            }
            (b.btnManageCategories.layoutParams as? LinearLayout.LayoutParams)?.apply {
                topMargin = if (isListMode) 0 else gap
                marginStart = if (isListMode) gap else 0
                b.btnManageCategories.layoutParams = this
            }
            b.searchClearChip.text = searchChipText
            b.searchClearChip.visibility = if (searchChipText.isNotEmpty()) View.VISIBLE else View.GONE
        }

        fun setCountText(text: String) {
            countText = text
            bound?.count?.text = text
        }

        fun setSortLabel(text: String) {
            sortText = text
            bound?.sortBtn?.text = text
        }

        fun setSearchChip(text: String) {
            searchChipText = text
            bound?.let { applyLayoutState(it) }
        }

        fun setListMode(listMode: Boolean) {
            isListMode = listMode
            bound?.let { applyLayoutState(it) }
        }

        fun setFeaturedVisible(visible: Boolean) {
            showFeatured = visible
            bound?.let { applyLayoutState(it) }
        }

        fun scrollChipsTo(position: Int) {
            bound?.categories?.scrollToPosition(position)
        }
    }

    // -----------------------------------------------------------------------
    // Text-only category list adapter (no images — ultra-fast TV browsing)
    // -----------------------------------------------------------------------

    private class CategoryListAdapter(
        private val onClick: (RowEntry) -> Unit
    ) : RecyclerView.Adapter<CategoryListAdapter.VH>() {

        private var rows: List<RowEntry> = emptyList()

        class VH(val binding: ItemCategoryListRowBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemCategoryListRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val entry = rows[position]
            holder.binding.catRowName.text = entry.title
            holder.binding.catRowCount.text = if (entry.count > 0) entry.count.toString() else "⋯"
            holder.binding.root.setOnClickListener { onClick(entry) }
        }

        fun submit(list: List<RowEntry>) {
            rows = list
            notifyDataSetChanged()
        }
    }

    // -----------------------------------------------------------------------
    // Smarters-style horizontal category rows adapter
    // -----------------------------------------------------------------------

    private class CategoryRowsAdapter(
        private val pool: RecyclerView.RecycledViewPool,
        private val loadRow: (RowEntry, (List<PosterItem>) -> Unit) -> Unit,
        private val onMore: (RowEntry) -> Unit,
        private val onItemClick: (PosterItem) -> Unit,
        private val onItemLongClick: (PosterItem) -> Unit,
        private val onItemFocus: (PosterItem) -> Unit
    ) : RecyclerView.Adapter<CategoryRowsAdapter.VH>() {

        private var rows: List<RowEntry> = emptyList()
        private var version: Int = 0

        class VH(val binding: ItemMediaCategoryRowBinding, val adapter: PosterAdapter) : RecyclerView.ViewHolder(binding.root) {
            var boundTag: String = ""
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemMediaCategoryRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            val adapter = PosterAdapter(
                onClick = onItemClick,
                onLongClick = onItemLongClick,
                onFocus = onItemFocus,
                gridMode = false
            )
            b.rowList.layoutManager = LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false).apply {
                initialPrefetchItemCount = 6
            }
            b.rowList.setRecycledViewPool(pool)
            b.rowList.setHasFixedSize(true)
            b.rowList.adapter = adapter
            return VH(b, adapter)
        }

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val entry = rows[position]
            val tag = "$version:${entry.categoryId}"
            holder.boundTag = tag
            holder.binding.rowTitle.text = entry.title
            holder.binding.rowCount.text = if (entry.count > 0) entry.count.toString() else "⋯"
            holder.binding.rowMore.setOnClickListener { onMore(entry) }
            holder.adapter.submit(emptyList())
            loadRow(entry) { items ->
                if (holder.boundTag == tag) {
                    holder.adapter.submit(items)
                }
            }
        }

        fun submit(list: List<RowEntry>, sortKey: String) {
            rows = list
            version = (version + 1) + sortKey.hashCode()
            notifyDataSetChanged()
        }
    }

    companion object {
        private const val MODE_ROWS = 0
        private const val MODE_LIST = 1
        private const val MODE_GRID = 2
        private const val PAGE_SIZE = 60
        private const val ROW_LIMIT = 15
        private const val STALKER_GRID_PREFILL = 28
        private const val CATEGORY_FAV = "__fav"
        private const val CATEGORY_UNCATEGORIZED = "__all_uncat"
    }
}
