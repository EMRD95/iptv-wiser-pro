package dev.openstream.tv.ui.details

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.api.TmdbImages
import dev.openstream.tv.data.api.XtreamClient
import dev.openstream.tv.data.db.EpisodeEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.MovieStreamEntity
import dev.openstream.tv.data.db.SeriesStreamEntity
import dev.openstream.tv.databinding.ActivityDetailsBinding
import dev.openstream.tv.ui.Nav
import dev.openstream.tv.ui.applyEdgeToEdgeInsets
import dev.openstream.tv.ui.adapters.ChipAdapter
import dev.openstream.tv.ui.adapters.EpisodeAdapter
import dev.openstream.tv.ui.adapters.EpisodeItem
import dev.openstream.tv.ui.adapters.PosterAdapter
import dev.openstream.tv.ui.adapters.PosterItem
import dev.openstream.tv.ui.common.Dialogs
import dev.openstream.tv.ui.common.ToastHelper
import dev.openstream.tv.util.Format
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class DetailsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_KIND = "kind"
        const val EXTRA_ID = "id"
    }

    private lateinit var b: ActivityDetailsBinding
    private val db by lazy { container.db }
    private val prefs by lazy { container.prefs }
    private val repo by lazy { container.repo }
    private val tmdb by lazy { container.tmdb }

    private var kind = "movie"
    private var id = ""
    private var profileId = 0L
    private var movie: MovieStreamEntity? = null
    private var series: SeriesStreamEntity? = null
    private var episodes: List<EpisodeEntity> = emptyList()
    private var visibleEpisodes: List<EpisodeEntity> = emptyList()
    private var seasons: List<Int> = emptyList()
    private var selectedSeason: Int = 1
    private var favorite = false
    private var resumeMs = 0L
    private var continueEntity: dev.openstream.tv.data.db.ContinueWatchingEntity? = null
    private var seriesHistory: Map<String, dev.openstream.tv.data.db.ContinueWatchingEntity> = emptyMap()
    private var resumeTarget: SeriesResumeTarget? = null
    private var trailerUrl: String = ""
    private var backdropUrl: String = ""

    private var seasonAdapter: ChipAdapter? = null
    private var episodeAdapter: EpisodeAdapter? = null
    private var relatedAdapter: PosterAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityDetailsBinding.inflate(layoutInflater)
        setContentView(b.root)
        applyEdgeToEdgeInsets(b.root)

        kind = intent.getStringExtra(EXTRA_KIND) ?: "movie"
        id = intent.getStringExtra(EXTRA_ID) ?: ""
        profileId = prefs.activeProfileId

        b.btnBack.setOnClickListener { finish() }
        b.playBtn.setOnClickListener { play() }
        b.resumeBtn.setOnClickListener { resume() }
        b.trailerBtn.setOnClickListener { openTrailer() }
        b.favBtn.setOnClickListener { toggleFavorite() }

        b.episodes.layoutManager = LinearLayoutManager(this)
        episodeAdapter = EpisodeAdapter { item -> playEpisode(item.entity) }
        b.episodes.adapter = episodeAdapter

        b.seasons.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        b.seasons.adapter = ChipAdapter(emptyList(), 0) { idx ->
            val s = seasons.getOrNull(idx) ?: return@ChipAdapter
            selectedSeason = s
            seasonAdapter?.setSelected(idx)
            showSeasonEpisodes()
        }.also { seasonAdapter = it }

        b.related.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        relatedAdapter = PosterAdapter(onClick = { item -> Nav.details(this, kind, item.id) })
        b.related.adapter = relatedAdapter

        lifecycleScope.launch {
            val blocked = withContext(Dispatchers.IO) {
                ParentalFilter.isStreamIdBlocked(db, profileId, prefs, kind, id)
            }
            if (blocked) {
                if (prefs.pin.isBlank()) {
                    ToastHelper.show(this@DetailsActivity, getString(R.string.details_not_found))
                    finish()
                    return@launch
                }
                Dialogs.input(
                    this@DetailsActivity,
                    getString(R.string.settings_parental_enter_pin),
                    numeric = true,
                    password = true,
                    onCancel = { finish() }
                ) { pin ->
                    if (pin == prefs.pin) {
                        lifecycleScope.launch { load() }
                    } else {
                        ToastHelper.show(this@DetailsActivity, getString(R.string.settings_parental_wrong_pin))
                        finish()
                    }
                }
            } else {
                load()
            }
        }
        b.playBtn.post {
            if (!isFinishing && b.playBtn.visibility == View.VISIBLE) {
                b.playBtn.requestFocus()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::b.isInitialized) {
            lifecycleScope.launch { refreshContinue() }
        }
    }

    private suspend fun load() {
        if (kind == "movie") {
            movie = db.movieDao().byStreamId(profileId, id)
            val m = movie
            if (m == null) {
                ToastHelper.show(this, getString(R.string.details_not_found))
                finish()
                return
            }
            bindHeader(m.name, m.icon, m.rating, "", "")
            loadImage(b.poster, m.icon)
            loadImage(b.backdrop, m.icon)
            b.plot.text = getString(R.string.details_no_plot)
            b.playBtn.text = getString(R.string.details_play)
            loadRelatedMovies(m)
            loadMovieInfo(m)
            enrichFromTmdb(m.name, m.tmdbId)
        } else {
            series = db.seriesDao().bySeriesId(profileId, id)
            val s = series
            if (s == null) {
                ToastHelper.show(this, getString(R.string.details_not_found))
                finish()
                return
            }
            bindHeader(s.name, s.cover, s.rating, s.releaseDate, s.genre)
            loadImage(b.poster, s.cover)
            loadImage(b.backdrop, s.backdrop.ifBlank { s.cover })
            b.plot.text = s.plot.ifBlank { getString(R.string.details_no_plot) }
            val credits = buildString {
                if (s.cast.isNotBlank()) appendLine(getString(R.string.details_cast) + ": " + s.cast)
                if (s.director.isNotBlank()) appendLine(getString(R.string.details_director) + ": " + s.director)
            }.trim()
            b.credits.text = credits
            b.credits.visibility = if (credits.isBlank()) View.GONE else View.VISIBLE
            trailerUrl = s.youtubeTrailer
            b.trailerBtn.visibility = if (trailerUrl.isNotBlank()) View.VISIBLE else View.GONE
            b.seasonsLabel.visibility = View.VISIBLE
            b.seasons.visibility = View.VISIBLE
            b.episodes.visibility = View.VISIBLE
            loadRelatedSeries(s)
            loadEpisodes(s)
            enrichFromTmdb(s.name, s.tmdbId)
        }
        observeFavorite()
        refreshContinue()
        observeFavoritesChange()
    }

    /**
     * Optional TMDB enrichment (Settings → Metadata). Only fills or upgrades fields: provider data
     * always wins for playback, TMDB brings the overview, cast photos, backdrop, trailer and a
     * normalized rating when the panel does not provide them.
     */
    private suspend fun enrichFromTmdb(name: String, tmdbIdHint: String) {
        if (!tmdb.isEnabled()) return
        val meta = try {
            tmdb.resolve(kind, id, name, tmdbIdHint)
        } catch (e: Exception) {
            null
        } ?: return

        if (meta.overview.isNotBlank()) {
            val current = b.plot.text?.toString().orEmpty()
            if (current.isBlank() || current == getString(R.string.details_no_plot) || meta.overview.length > current.length + 20) {
                b.plot.text = meta.overview
            }
        }
        if (meta.genres.isNotEmpty()) {
            b.genre.text = meta.genres.joinToString(", ")
            b.genre.visibility = View.VISIBLE
        }
        val credits = buildString {
            if (meta.cast.isNotEmpty()) appendLine(getString(R.string.details_cast) + ": " + meta.cast.take(8).joinToString(", "))
            if (meta.director.isNotBlank()) appendLine(getString(R.string.details_director) + ": " + meta.director)
            append(getString(R.string.tmdb_credit))
        }.trim()
        if (meta.cast.isNotEmpty() || meta.director.isNotBlank()) {
            b.credits.text = credits
            b.credits.visibility = View.VISIBLE
        }

        val parts = ArrayList<String>()
        if (meta.rating > 0.0) {
            b.ratingBig.visibility = View.VISIBLE
            b.ratingBig.text = String.format(Locale.US, "%.1f", meta.rating)
            parts.add("★ " + String.format(Locale.US, "%.1f", meta.rating) + " TMDB")
        }
        meta.year?.let { parts.add(it.toString()) }
        meta.runtime?.let { mins ->
            if (kind == "movie") parts.add(Format.durationHuman(mins * 60))
            else parts.add(getString(R.string.details_episode_runtime, mins))
        }
        if (parts.isNotEmpty()) b.meta.text = parts.joinToString(" · ")

        if (!meta.backdropPath.isNullOrBlank()) loadImage(b.backdrop, TmdbImages.backdrop(meta.backdropPath))
        if (!meta.posterPath.isNullOrBlank()) loadImage(b.poster, TmdbImages.poster(meta.posterPath))
        if (!meta.posterPath.isNullOrBlank() && movie != null && movie!!.icon.isBlank()) loadImage(b.poster, TmdbImages.poster(meta.posterPath))
        if (!meta.trailerKey.isNullOrBlank() && trailerUrl.isBlank()) {
            trailerUrl = meta.trailerKey
            b.trailerBtn.visibility = View.VISIBLE
        }
    }

    private fun bindHeader(name: String, icon: String, rating: String, release: String, genre: String) {
        b.title.text = name
        val star = Format.ratingStars(rating)
        if (star.isNotEmpty()) {
            b.ratingBig.visibility = View.VISIBLE
            b.ratingBig.text = star
        } else {
            b.ratingBig.visibility = View.GONE
        }
        val metaParts = ArrayList<String>()
        if (star.isNotEmpty()) metaParts.add("★ $star")
        if (release.isNotBlank()) metaParts.add(release.take(10))
        b.meta.text = metaParts.joinToString(" · ")
        if (genre.isNotBlank()) {
            b.genre.text = genre
            b.genre.visibility = View.VISIBLE
        } else b.genre.visibility = View.GONE
    }

    private fun loadImage(view: android.widget.ImageView, url: String) {
        view.load(url.ifBlank { null }) {
            crossfade(true)
            placeholder(R.drawable.bg_poster)
            error(R.drawable.bg_poster)
        }
    }

    private suspend fun loadMovieInfo(m: MovieStreamEntity) {
            val profile = db.profileDao().byId(profileId) ?: return
            val info = try {
                repo.downloadVodInfo(profile, m.streamId)
            } catch (e: Exception) {
                null
            } ?: return
            if (info.plot.isNotBlank()) b.plot.text = info.plot
            val credits = buildString {
                if (info.cast.isNotBlank()) appendLine(getString(R.string.details_cast) + ": " + info.cast)
                if (info.director.isNotBlank()) appendLine(getString(R.string.details_director) + ": " + info.director)
            }.trim()
            b.credits.text = credits
            b.credits.visibility = if (credits.isBlank()) View.GONE else View.VISIBLE
            val parts = ArrayList<String>()
            val star = Format.ratingStars(m.rating)
            if (star.isNotEmpty()) parts.add("★ $star")
            if (info.releaseDate.isNotBlank()) parts.add(info.releaseDate.take(10))
            val durSecs = XtreamClient.parseDurationToSecs(info.duration)
            if (durSecs > 0) parts.add(Format.durationHuman(durSecs))
            b.meta.text = parts.joinToString(" · ")
            if (info.genre.isNotBlank()) {
                b.genre.text = info.genre
                b.genre.visibility = View.VISIBLE
            }
            trailerUrl = info.trailer
            b.trailerBtn.visibility = if (trailerUrl.isNotBlank()) View.VISIBLE else View.GONE
            val backdrop = info.backdrop
            if (backdrop.isNotBlank()) loadImage(b.backdrop, backdrop)
    }

    private suspend fun loadEpisodes(s: SeriesStreamEntity) {
            val profile = db.profileDao().byId(profileId) ?: return
            val list = try {
                withContext(Dispatchers.IO) { repo.downloadSeriesInfo(profile, s) }
            } catch (e: Exception) {
                episodes
            }
            episodes = list
            seasons = list.map { it.season }.distinct().sorted()
            if (seasons.isEmpty()) {
                b.episodes.visibility = View.GONE
                b.seasons.visibility = View.GONE
                b.seasonsLabel.visibility = View.GONE
                ToastHelper.show(this@DetailsActivity, getString(R.string.details_series_empty))
                return
            }
            val history = db.continueDao().listForSeries(profileId, id)
            val target = resolveSeriesResumeTarget(list, history)
            if (target != null && seasons.contains(target.episode.season)) {
                selectedSeason = target.episode.season
            }
            if (!seasons.contains(selectedSeason)) selectedSeason = seasons.first()
            val labels = seasons.map { getString(R.string.details_pick_season, it) }
            seasonAdapter?.submit(labels, seasons.indexOf(selectedSeason).coerceAtLeast(0))
            refreshContinue()
    }

    private fun showSeasonEpisodes() {
        val list = episodes.filter { it.season == selectedSeason }
        visibleEpisodes = list
        val items = list.map { ep ->
            val h = seriesHistory[ep.episodeId]
            val completed = h?.completed == true
            val pct = when {
                completed -> 100
                h != null && h.durationMs > 0 -> ((h.positionMs.toFloat() / h.durationMs) * 100).toInt().coerceIn(1, 99)
                else -> 0
            }
            EpisodeItem(ep, pct, if (h != null && !completed) h.positionMs else 0L, completed = completed)
        }
        episodeAdapter?.submit(items)
    }

    private suspend fun refreshContinue() {
        if (kind == "movie") {
            val c = db.continueDao().find(profileId, "movie", id)
            continueEntity = c
            if (c != null && !c.completed && c.positionMs > 60_000L) {
                resumeMs = c.positionMs
                b.resumeBtn.visibility = View.VISIBLE
                b.resumeBtn.text = getString(R.string.details_resume, Format.duration(c.positionMs))
                b.playBtn.text = getString(R.string.details_start_over)
                val focusOnTop = currentFocus == null || currentFocus === b.playBtn
                if (focusOnTop) {
                    b.resumeBtn.post {
                        if (!isFinishing && b.resumeBtn.visibility == View.VISIBLE) {
                            b.resumeBtn.requestFocus()
                        }
                    }
                }
            } else {
                resumeMs = 0L
                b.resumeBtn.visibility = View.GONE
                b.playBtn.text = getString(R.string.details_play)
            }
            return
        }

        val prevTargetId = resumeTarget?.episode?.episodeId
        val history = db.continueDao().listForSeries(profileId, id)
        seriesHistory = history.associateBy { it.streamId }
        continueEntity = history.maxByOrNull { it.updatedAt }
        val target = resolveSeriesResumeTarget(episodes, history)
        resumeTarget = target
        if (target != null) {
            resumeMs = target.resumeMs
            b.resumeBtn.visibility = View.VISIBLE
            b.resumeBtn.text = if (!target.isNextAfterCompleted && target.resumeMs > 60_000L) {
                getString(
                    R.string.details_resume_episode_at,
                    target.episode.season,
                    target.episode.episode,
                    Format.duration(target.resumeMs)
                )
            } else {
                getString(R.string.details_resume_episode, target.episode.season, target.episode.episode)
            }
            b.playBtn.text = getString(R.string.details_start_over)
            if (prevTargetId != target.episode.episodeId && seasons.contains(target.episode.season)) {
                selectedSeason = target.episode.season
                seasonAdapter?.setSelected(seasons.indexOf(selectedSeason).coerceAtLeast(0))
            }
            val focusOnTop = currentFocus == null || currentFocus === b.playBtn
            if (focusOnTop) {
                b.resumeBtn.post {
                    if (!isFinishing && b.resumeBtn.visibility == View.VISIBLE) {
                        b.resumeBtn.requestFocus()
                    }
                }
            }
        } else {
            resumeMs = 0L
            b.resumeBtn.visibility = View.GONE
            b.playBtn.text = getString(R.string.details_play)
        }
        showSeasonEpisodes()
    }

    private fun play() {
        if (kind == "movie") {
            val m = movie ?: return
            Nav.playMovie(this, profileId, m, 0)
        } else {
            val s = series ?: return
            val ep = resumeTarget?.episode
                ?: episodes.firstOrNull { it.episode == 1 && it.season == seasons.firstOrNull() }
                ?: episodes.firstOrNull()
            if (ep != null) {
                Nav.playEpisode(this, profileId, s, ep, 0)
            } else ToastHelper.show(this, getString(R.string.details_series_empty))
        }
    }

    private fun resume() {
        if (kind == "movie") {
            val c = continueEntity ?: return
            val m = movie ?: return
            Nav.playMovie(this, profileId, m, c.positionMs)
        } else {
            val target = resumeTarget ?: return
            focusEpisodeRow(target.episode)
        }
    }

    private fun focusEpisodeRow(ep: EpisodeEntity) {
        if (selectedSeason != ep.season && seasons.contains(ep.season)) {
            selectedSeason = ep.season
            seasonAdapter?.setSelected(seasons.indexOf(ep.season).coerceAtLeast(0))
            showSeasonEpisodes()
        }
        val pos = visibleEpisodes.indexOfFirst { it.episodeId == ep.episodeId }
        if (pos < 0) return
        val scrollAndFocus: (View) -> Unit = { rowView ->
            val offset = (48 * resources.displayMetrics.density).toInt()
            val targetY = (b.episodes.top + rowView.top - offset).coerceAtLeast(0)
            b.detailsScroll.smoothScrollTo(0, targetY)
            rowView.requestFocus()
        }
        b.episodes.post {
            if (isFinishing) return@post
            val rowView = b.episodes.findViewHolderForAdapterPosition(pos)?.itemView
            if (rowView != null) {
                scrollAndFocus(rowView)
            } else {
                b.episodes.scrollToPosition(pos)
                b.episodes.post {
                    if (isFinishing) return@post
                    b.episodes.findViewHolderForAdapterPosition(pos)?.itemView?.let(scrollAndFocus)
                }
            }
        }
    }

    private fun playEpisode(ep: EpisodeEntity) {
        val s = series ?: return
        val h = seriesHistory[ep.episodeId]
        val resume = if (h != null && !h.completed) h.positionMs else 0L
        Nav.playEpisode(this, profileId, s, ep, resume)
    }

    private fun openTrailer() {
        if (trailerUrl.isBlank()) return
        val url = trailerUrl.trim()
        val finalUrl = when {
            url.startsWith("http") -> url
            url.length == 11 -> "https://www.youtube.com/watch?v=$url"
            else -> "https://www.youtube.com/results?search_query=" + Uri.encode(url)
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(finalUrl)))
        } catch (e: Exception) {
            ToastHelper.show(this, getString(R.string.player_external_missing))
        }
    }

    private fun favKind(): String = if (kind == "movie") "movie" else "series"

    private fun observeFavorite() {
        lifecycleScope.launch {
            favorite = db.favoriteDao().isFavorite(profileId, favKind(), id) > 0
            updateFavIcon()
        }
        lifecycleScope.launch {
            db.favoriteDao().observeKind(profileId, favKind()).collect { list ->
                favorite = list.any { it.streamId == id }
                updateFavIcon()
            }
        }
    }

    private fun observeFavoritesChange() {
        // Related posters need their favorite flag refreshed when the user toggles.
        lifecycleScope.launch {
            db.favoriteDao().observeKind(profileId, favKind()).collect {
                relatedAdapter?.notifyDataSetChanged()
            }
        }
    }

    private fun updateFavIcon() {
        b.favBtn.setImageResource(if (favorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        b.favBtn.setColorFilter(androidx.core.content.ContextCompat.getColor(this, if (favorite) R.color.favRed else R.color.white))
    }

    private fun toggleFavorite() {
        lifecycleScope.launch {
            if (favorite) {
                db.favoriteDao().delete(profileId, favKind(), id)
                ToastHelper.show(this@DetailsActivity, getString(R.string.removed_from_favorites))
            } else {
                db.favoriteDao().insert(
                    FavoriteEntity(
                        profileId = profileId,
                        kind = favKind(),
                        streamId = id,
                        name = b.title.text.toString(),
                        icon = movie?.icon ?: series?.cover ?: "",
                        categoryId = movie?.categoryId ?: series?.categoryId ?: ""
                    )
                )
                ToastHelper.show(this@DetailsActivity, getString(R.string.added_to_favorites))
            }
            favorite = !favorite
            updateFavIcon()
        }
    }

    private fun loadRelatedMovies(m: MovieStreamEntity) {
        lifecycleScope.launch {
            val favs = withContext(Dispatchers.IO) { db.favoriteDao().ids(profileId, "movie").toSet() }
            val list = withContext(Dispatchers.IO) {
                db.movieDao().streams(profileId, m.categoryId).filter { it.streamId != m.streamId }.take(16)
            }
            val items = list.map { PosterItem("movie", it.streamId, it.name, "", it.icon, it.rating, 0, favs.contains(it.streamId)) }
            if (items.isEmpty()) return@launch
            b.relatedLabel.visibility = View.VISIBLE
            b.related.visibility = View.VISIBLE
            relatedAdapter?.submit(items)
        }
    }

    private fun loadRelatedSeries(s: SeriesStreamEntity) {
        lifecycleScope.launch {
            val favs = withContext(Dispatchers.IO) { db.favoriteDao().ids(profileId, "series").toSet() }
            val list = withContext(Dispatchers.IO) {
                db.seriesDao().streams(profileId, s.categoryId).filter { it.seriesId != s.seriesId }.take(16)
            }
            val items = list.map { PosterItem("series", it.seriesId, it.name, "", it.cover, it.rating, 0, favs.contains(it.seriesId)) }
            if (items.isEmpty()) return@launch
            b.relatedLabel.visibility = View.VISIBLE
            b.related.visibility = View.VISIBLE
            relatedAdapter?.submit(items)
        }
    }
}

internal data class SeriesResumeTarget(
    val episode: EpisodeEntity,
    val resumeMs: Long,
    val isNextAfterCompleted: Boolean
)

/**
 * Resolves the episode that "Resume" should focus in a series:
 * - if the latest history item is still in progress, focus that episode with its saved position;
 * - if the latest history item is completed, advance to the next episode in season/episode order
 *   (falling back to the completed episode if it was the finale).
 */
internal fun resolveSeriesResumeTarget(
    episodes: List<EpisodeEntity>,
    history: List<dev.openstream.tv.data.db.ContinueWatchingEntity>
): SeriesResumeTarget? {
    if (episodes.isEmpty() || history.isEmpty()) return null
    val latest = history.maxByOrNull { it.updatedAt } ?: return null
    val latestEp = episodes.firstOrNull { it.episodeId == latest.streamId }
        ?: episodes.firstOrNull { it.season == latest.season && it.episode == latest.episode }
    if (!latest.completed && latest.positionMs > 0L) {
        return latestEp?.let { SeriesResumeTarget(it, latest.positionMs, isNextAfterCompleted = false) }
    }
    val ordered = episodes.sortedWith(compareBy({ it.season }, { it.episode }))
    val nextEp = ordered.firstOrNull {
        it.season > latest.season || (it.season == latest.season && it.episode > latest.episode)
    }
    return if (nextEp != null) {
        SeriesResumeTarget(nextEp, 0L, isNextAfterCompleted = true)
    } else {
        latestEp?.let { SeriesResumeTarget(it, 0L, isNextAfterCompleted = false) }
    }
}
