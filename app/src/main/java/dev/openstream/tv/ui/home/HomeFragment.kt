package dev.openstream.tv.ui.home

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.db.ContinueWatchingEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.MovieStreamEntity
import dev.openstream.tv.data.db.RecentLiveEntity
import dev.openstream.tv.data.db.SeriesStreamEntity
import dev.openstream.tv.data.repo.SyncState
import dev.openstream.tv.databinding.FragmentHomeBinding
import dev.openstream.tv.databinding.ViewSectionBinding
import dev.openstream.tv.ui.MainActivity
import dev.openstream.tv.ui.Nav
import dev.openstream.tv.ui.adapters.ContinuePosterAdapter
import dev.openstream.tv.ui.adapters.PosterAdapter
import dev.openstream.tv.ui.adapters.PosterItem
import dev.openstream.tv.ui.common.ToastHelper
import dev.openstream.tv.util.Format
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HomeFragment : Fragment() {

    private var _b: FragmentHomeBinding? = null
    private val b get() = _b!!
    private val prefs by lazy { requireContext().container.prefs }
    private val db by lazy { requireContext().container.db }
    private val repo by lazy { requireContext().container.repo }

    private var profileId = 0L
    private var continueItems: List<ContinueWatchingEntity> = emptyList()
    private var seriesMeta: Map<String, SeriesStreamEntity> = emptyMap()
    private var recentMovies: List<MovieStreamEntity> = emptyList()
    private var recentSeries: List<SeriesStreamEntity> = emptyList()
    private var favorites: List<FavoriteEntity> = emptyList()
    private var recentLive: List<RecentLiveEntity> = emptyList()
    private var favMovieIds: Set<String> = emptySet()
    private var favSeriesIds: Set<String> = emptySet()

    private data class HeroItem(
        val kind: String,
        val id: String,
        val title: String,
        val rating: String,
        val release: String,
        val genre: String,
        val plot: String,
        val backdrop: String
    )

    private var heroList: List<HeroItem> = emptyList()
    private var heroIndex = 0
    private var heroJob: Job? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentHomeBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        profileId = prefs.activeProfileId

        b.heroWatchBtn.setOnClickListener {
            val h = heroList.getOrNull(heroIndex)
            if (h != null) {
                Nav.details(requireContext(), h.kind, h.id)
            } else {
                (activity as? MainActivity)?.selectTab(MainActivity.TAB_LIVE)
            }
        }
        b.heroSecondaryBtn.setOnClickListener {
            Nav.epg(requireContext(), profileId)
        }

        observeFlows()
    }

    private fun observeFlows() {
        viewLifecycleOwner.lifecycleScope.launch {
            db.continueDao().observe(profileId, 200).collect { raw ->
                val items = withContext(Dispatchers.IO) {
                    ParentalFilter.filterContinue(db, profileId, prefs, raw)
                }
                continueItems = items
                val sids = items.asSequence()
                    .filter { it.kind == "episode" && it.seriesId.isNotBlank() }
                    .map { it.seriesId }
                    .distinct()
                    .toList()
                seriesMeta = withContext(Dispatchers.IO) {
                    sids.mapNotNull { sid -> db.seriesDao().bySeriesId(profileId, sid)?.let { sid to it } }.toMap()
                }
                render()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            db.favoriteDao().observe(profileId).collect { raw ->
                favorites = withContext(Dispatchers.IO) {
                    ParentalFilter.filterFavorites(db, profileId, prefs, raw)
                }
                render()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            db.favoriteDao().observeKind(profileId, "movie").collect { favMovieIds = it.map { f -> f.streamId }.toSet() }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            db.favoriteDao().observeKind(profileId, "series").collect { favSeriesIds = it.map { f -> f.streamId }.toSet() }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            repo.syncState.collect { state ->
                if (state is SyncState.Done) {
                    loadStatic()
                    render()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        profileId = prefs.activeProfileId
        viewLifecycleOwner.lifecycleScope.launch {
            loadStatic()
            render()
        }
        startHeroCycle()
    }

    override fun onPause() {
        heroJob?.cancel()
        super.onPause()
    }

    private suspend fun loadStatic() {
        withContext(Dispatchers.IO) {
            if (ParentalFilter.isActive(prefs)) {
                val blockedMovies = ParentalFilter.sqlBlockedArg(prefs, "movie")
                val blockedSeries = ParentalFilter.sqlBlockedArg(prefs, "series")
                recentMovies = db.movieDao().recentAllFiltered(profileId, 18, blockedMovies)
                recentSeries = db.seriesDao().recentAllFiltered(profileId, 18, blockedSeries)
                recentLive = ParentalFilter.filterRecentLive(db, profileId, prefs, db.recentLiveDao().list(profileId, 14))
                val rawContinue = db.continueDao().list(profileId, 200)
                continueItems = ParentalFilter.filterContinue(db, profileId, prefs, rawContinue)
                val sids = continueItems.asSequence()
                    .filter { it.kind == "episode" && it.seriesId.isNotBlank() }
                    .map { it.seriesId }
                    .distinct()
                    .toList()
                seriesMeta = sids.mapNotNull { sid -> db.seriesDao().bySeriesId(profileId, sid)?.let { sid to it } }.toMap()
                favorites = ParentalFilter.filterFavorites(db, profileId, prefs, db.favoriteDao().all(profileId))
            } else {
                recentMovies = db.movieDao().recentAll(profileId, 18)
                recentSeries = db.seriesDao().recentAll(profileId, 18)
                recentLive = db.recentLiveDao().list(profileId, 14)
                continueItems = db.continueDao().list(profileId, 200)
                val sids = continueItems.asSequence()
                    .filter { it.kind == "episode" && it.seriesId.isNotBlank() }
                    .map { it.seriesId }
                    .distinct()
                    .toList()
                seriesMeta = sids.mapNotNull { sid -> db.seriesDao().bySeriesId(profileId, sid)?.let { sid to it } }.toMap()
                favorites = db.favoriteDao().all(profileId)
            }
        }
    }

    private fun rebuildHeroList() {
        val list = ArrayList<HeroItem>()
        recentMovies.take(4).forEach { m ->
            list.add(
                HeroItem(
                    kind = "movie",
                    id = m.streamId,
                    title = m.name,
                    rating = m.rating,
                    release = "",
                    genre = getString(R.string.tab_movies),
                    plot = if (prefs.lastSyncAt > 0) getString(R.string.home_last_sync, Format.dateShort(prefs.lastSyncAt)) else "",
                    backdrop = m.icon
                )
            )
        }
        recentSeries.take(3).forEach { s ->
            list.add(
                HeroItem(
                    kind = "series",
                    id = s.seriesId,
                    title = s.name,
                    rating = s.rating,
                    release = s.releaseDate.take(4),
                    genre = s.genre.ifBlank { getString(R.string.tab_series) },
                    plot = s.plot,
                    backdrop = s.backdrop.ifBlank { s.cover }
                )
            )
        }
        heroList = list
        if (heroIndex >= heroList.size) heroIndex = 0
        renderHero()
    }

    private fun renderHero() {
        if (_b == null) return
        val h = heroList.getOrNull(heroIndex)
        if (h == null) {
            b.hello.text = getString(R.string.home_hello)
            b.heroRatingPill.visibility = View.GONE
            b.heroReleasePill.visibility = View.GONE
            b.heroQualityBadge.visibility = View.GONE
            b.heroGenre.visibility = View.GONE
            b.subtitle.text = if (prefs.lastSyncAt > 0) {
                getString(R.string.home_last_sync, Format.dateShort(prefs.lastSyncAt))
            } else {
                getString(R.string.home_empty_body)
            }
            b.heroWatchBtn.text = getString(R.string.tab_live)
            b.heroBackdrop.setImageDrawable(null)
            b.heroDots.removeAllViews()
            return
        }

        b.hello.text = h.title
        val heroStar = Format.ratingStars(h.rating)
        if (heroStar.isNotEmpty()) {
            b.heroRatingPill.visibility = View.VISIBLE
            b.heroRatingText.text = heroStar
        } else {
            b.heroRatingPill.visibility = View.GONE
        }
        if (h.release.isNotBlank()) {
            b.heroReleasePill.visibility = View.VISIBLE
            b.heroReleasePill.text = h.release
        } else {
            b.heroReleasePill.visibility = View.GONE
        }
        b.heroQualityBadge.visibility = View.VISIBLE
        if (h.genre.isNotBlank()) {
            b.heroGenre.visibility = View.VISIBLE
            b.heroGenre.text = h.genre
        } else {
            b.heroGenre.visibility = View.GONE
        }
        b.subtitle.text = h.plot.ifBlank {
            if (prefs.lastSyncAt > 0) getString(R.string.home_last_sync, Format.dateShort(prefs.lastSyncAt)) else ""
        }
        b.heroWatchBtn.text = getString(R.string.watch_now)
        b.heroBackdrop.load(h.backdrop.ifBlank { null }) {
            crossfade(true)
            error(R.color.surface)
        }

        val density = resources.displayMetrics.density
        b.heroDots.removeAllViews()
        if (heroList.size > 1) {
            heroList.forEachIndexed { i, _ ->
                val active = i == heroIndex
                val dot = View(requireContext()).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ((if (active) 10 else 6) * density).toInt(),
                        ((if (active) 10 else 6) * density).toInt()
                    ).apply {
                        marginStart = (4 * density).toInt()
                        marginEnd = (4 * density).toInt()
                    }
                    setBackgroundResource(if (active) R.drawable.bg_dot_active else R.drawable.bg_dot_inactive)
                    setOnClickListener {
                        heroIndex = i
                        renderHero()
                    }
                }
                b.heroDots.addView(dot)
            }
        }
    }

    private fun startHeroCycle() {
        heroJob?.cancel()
        heroJob = viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                delay(6000)
                if (_b != null && heroList.size > 1) {
                    heroIndex = (heroIndex + 1) % heroList.size
                    renderHero()
                }
            }
        }
    }

    private fun previewHeroFromItem(item: PosterItem) {
        if (_b == null) return
        if (item.kind != "movie" && item.kind != "series") return
        val idx = heroList.indexOfFirst { it.kind == item.kind && it.id == item.id }
        if (idx >= 0) {
            heroIndex = idx
            renderHero()
            return
        }
        b.hello.text = item.title
        val itemStar = Format.ratingStars(item.rating)
        if (itemStar.isNotEmpty()) {
            b.heroRatingPill.visibility = View.VISIBLE
            b.heroRatingText.text = itemStar
        } else {
            b.heroRatingPill.visibility = View.GONE
        }
        b.heroGenre.visibility = View.VISIBLE
        b.heroGenre.text = if (item.kind == "movie") getString(R.string.tab_movies) else getString(R.string.tab_series)
        b.heroBackdrop.load(item.poster.ifBlank { null }) { crossfade(true) }
    }

    private fun render() {
        if (_b == null) return
        rebuildHeroList()
        b.sections.removeAllViews()

        val count = recentMovies.size + recentSeries.size + recentLive.size

        // Top picks / Recently added movies
        addPosterSection(
            title = getString(R.string.top_picks),
            items = recentMovies.map { m ->
                PosterItem("movie", m.streamId, m.name, "", m.icon, m.rating, 0, favMovieIds.contains(m.streamId))
            },
            onMore = { (activity as? MainActivity)?.selectTab(MainActivity.TAB_MOVIES) },
            onClick = { item -> Nav.details(requireContext(), "movie", item.id) },
            onLongClick = { item -> toggleFavorite("movie", item) }
        )

        // Continue Watching Movies (widescreen Smarters Pro cards)
        val contMovies = continueItems.filter { it.kind == "movie" && !it.completed && it.positionMs > 0L }.map { c ->
            val pct = if (c.durationMs > 0) ((c.positionMs.toFloat() / c.durationMs) * 100).toInt().coerceIn(1, 99) else 0
            PosterItem(
                kind = "continue",
                id = c.kind + ":" + c.streamId,
                title = c.title.ifBlank { c.subtitle },
                subtitle = Format.duration(c.positionMs),
                poster = c.poster,
                progress = pct
            )
        }
        addContinueSection(getString(R.string.home_continue_movies), contMovies) { item ->
            val c = continueItems.firstOrNull { it.kind + ":" + it.streamId == item.id }
            if (c != null) openContinue(c)
        }

        // Continue Watching Series (one Series card per series, opening the series details panel)
        val contSeries = groupContinueSeries(continueItems).map { c ->
            val s = seriesMeta[c.seriesId]
            val pct = when {
                c.completed -> 100
                c.durationMs > 0 -> ((c.positionMs.toFloat() / c.durationMs) * 100).toInt().coerceIn(1, 99)
                else -> 0
            }
            val sub = if (c.completed) {
                "S${c.season}E${c.episode}"
            } else {
                "S${c.season}E${c.episode} · ${Format.duration(c.positionMs)}"
            }
            PosterItem(
                kind = "series",
                id = c.seriesId.ifBlank { c.streamId },
                title = s?.name?.ifBlank { c.subtitle } ?: c.subtitle.ifBlank { c.title },
                subtitle = sub,
                poster = s?.backdrop?.ifBlank { s.cover }?.ifBlank { c.poster } ?: c.poster,
                rating = s?.rating.orEmpty(),
                progress = pct
            )
        }
        addContinueSection(getString(R.string.home_continue_series), contSeries) { item ->
            Nav.details(requireContext(), "series", item.id)
        }

        // Recently added series
        addPosterSection(
            title = getString(R.string.home_recent_series),
            items = recentSeries.map { s ->
                PosterItem("series", s.seriesId, s.name, "", s.cover, s.rating, 0, favSeriesIds.contains(s.seriesId))
            },
            onMore = { (activity as? MainActivity)?.selectTab(MainActivity.TAB_SERIES) },
            onClick = { item -> Nav.details(requireContext(), "series", item.id) },
            onLongClick = { item -> toggleFavorite("series", item) }
        )

        // Favorites
        addPosterSection(
            title = getString(R.string.home_favorites),
            items = favorites.take(18).map { f ->
                PosterItem(
                    kind = f.kind,
                    id = f.streamId,
                    title = f.name,
                    subtitle = when (f.kind) {
                        "live" -> getString(R.string.tab_live)
                        "movie" -> getString(R.string.tab_movies)
                        else -> getString(R.string.tab_series)
                    },
                    poster = f.icon,
                    favorite = true
                )
            },
            onMore = null,
            onClick = { item -> openFavorite(item.kind, item.id) },
            onLongClick = { item -> toggleFavorite(item.kind, item) }
        )

        // Recently watched live
        addPosterSection(
            title = getString(R.string.home_recent_live),
            items = recentLive.map { r ->
                PosterItem(
                    "live",
                    r.streamId,
                    r.name,
                    r.categoryId.takeIf { it.startsWith("m3u:") }?.removePrefix("m3u:") ?: "",
                    r.icon
                )
            },
            onMore = { (activity as? MainActivity)?.selectTab(MainActivity.TAB_LIVE) },
            onClick = { item -> openFavorite("live", item.id) }
        )

        b.emptyState.visibility = if (b.sections.childCount == 0 && count == 0) View.VISIBLE else View.GONE
        if (b.sections.childCount == 0 && count == 0) {
            b.emptyBody.text = getString(R.string.home_empty_body)
        }
    }

    private fun addPosterSection(
        title: String,
        items: List<PosterItem>,
        onMore: (() -> Unit)?,
        onClick: (PosterItem) -> Unit,
        onLongClick: ((PosterItem) -> Unit)? = null
    ) {
        if (items.isEmpty()) return
        val sv = ViewSectionBinding.inflate(layoutInflater, b.sections, false)
        sv.sectionTitle.text = title
        if (onMore != null) {
            sv.sectionMore.visibility = View.VISIBLE
            sv.sectionMore.setOnClickListener { onMore() }
        } else {
            sv.sectionMore.visibility = View.GONE
        }
        sv.sectionList.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)
        sv.sectionList.setHasFixedSize(true)
        val adapter = PosterAdapter(
            onClick = onClick,
            onLongClick = onLongClick,
            onFocus = { item -> previewHeroFromItem(item) }
        )
        sv.sectionList.adapter = adapter
        adapter.submit(items)
        b.sections.addView(sv.root)
    }

    private fun addContinueSection(title: String, items: List<PosterItem>, onClick: (PosterItem) -> Unit) {
        if (items.isEmpty()) return
        val sv = ViewSectionBinding.inflate(layoutInflater, b.sections, false)
        sv.sectionTitle.text = title
        sv.sectionMore.visibility = View.GONE
        sv.sectionList.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)
        sv.sectionList.setHasFixedSize(true)
        val adapter = ContinuePosterAdapter(
            onClick = onClick,
            onFocus = { item -> previewHeroFromItem(item) }
        )
        sv.sectionList.adapter = adapter
        adapter.submit(items)
        b.sections.addView(sv.root)
    }

    private fun openContinue(c: ContinueWatchingEntity) {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            if (c.kind == "movie") {
                val movie = withContext(Dispatchers.IO) { db.movieDao().byStreamId(profileId, c.streamId) }
                if (movie != null) Nav.playMovie(ctx, profileId, movie, c.positionMs)
            } else {
                Nav.details(ctx, "series", c.seriesId)
            }
        }
    }

    private fun openFavorite(kind: String, id: String) {
        val ctx = context ?: return
        when (kind) {
            "live" -> viewLifecycleOwner.lifecycleScope.launch {
                val s = withContext(Dispatchers.IO) { db.liveDao().byStreamId(profileId, id) }
                if (s != null) Nav.playLive(ctx, profileId, s) else ToastHelper.show(ctx, getString(R.string.error_no_content))
            }
            "movie" -> Nav.details(ctx, "movie", id)
            else -> Nav.details(ctx, "series", id)
        }
    }

    private fun toggleFavorite(kind: String, item: PosterItem) {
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
        }
    }

    override fun onDestroyView() {
        heroJob?.cancel()
        super.onDestroyView()
        _b = null
    }
}

/** Pure helper returning one most-recent continue entry per series, newest first. */
internal fun groupContinueSeries(items: List<ContinueWatchingEntity>): List<ContinueWatchingEntity> {
    return items.asSequence()
        .filter { it.kind == "episode" }
        .groupBy { it.seriesId.ifBlank { it.streamId } }
        .values
        .mapNotNull { group -> group.maxByOrNull { it.updatedAt } }
        .sortedByDescending { it.updatedAt }
}
