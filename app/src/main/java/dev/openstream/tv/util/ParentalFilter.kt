package dev.openstream.tv.util

import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.db.ContinueWatchingEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.MovieStreamEntity
import dev.openstream.tv.data.db.RecentLiveEntity
import dev.openstream.tv.data.db.ReminderEntity
import dev.openstream.tv.data.db.SeriesStreamEntity
import dev.openstream.tv.data.prefs.AppPrefs

/**
 * Single source of truth for strict parental control filtering across all screens and players.
 *
 * When [AppPrefs.parentalEnabled] is true, ANY category flagged `restricted = 1` in Room OR listed
 * in [AppPrefs.restrictedCategories] (`"<kind>:<categoryId>"`) — and ANY stream flagged `isAdult`
 * — is completely hidden from lists, counts, hero carousels, search, continue watching, favorites,
 * recent channels, EPG, reminders, multi-screen, and random surfing.
 */
object ParentalFilter {

    /** Stable sentinel passed to SQL `NOT IN (:blocked)` when the user has not picked any category IDs. */
    const val SQL_NONE_SENTINEL = "__wiser_parental_none__"

    /** Stay comfortably under SQLite's historical 999 bind-parameter limit on older Android builds. */
    private const val SQL_BATCH_SIZE = 900
    private const val FALLBACK_PAGE_SIZE = 250

    /** Preloaded snapshot of parental state + blocked category IDs across all three media kinds. */
    data class ParentalSnapshot(
        val active: Boolean,
        val blockedLive: Set<String> = emptySet(),
        val blockedMovies: Set<String> = emptySet(),
        val blockedSeries: Set<String> = emptySet()
    )

    fun isActive(prefs: AppPrefs): Boolean = prefs.parentalEnabled

    /** Change-detection token so fragments reload immediately when returning from Settings. */
    fun signature(prefs: AppPrefs): String =
        "${prefs.parentalEnabled}|${prefs.restrictedCategories.sorted().joinToString(",")}"

    /** User-selected restricted category IDs for a given kind (`live` | `movie` | `series`). */
    fun userBlockedIds(prefs: AppPrefs, kind: String): Set<String> {
        if (!prefs.parentalEnabled) return emptySet()
        val prefix = "$kind:"
        return prefs.restrictedCategories
            .asSequence()
            .filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .toSet()
    }

    /** Non-empty list safe to bind into SQLite `NOT IN (:blocked)`. */
    fun sqlBlockedArg(prefs: AppPrefs, kind: String): List<String> {
        val ids = userBlockedIds(prefs, kind)
        return if (ids.isEmpty()) listOf(SQL_NONE_SENTINEL) else ids.toList()
    }

    /** Load all three blocked category sets once (tiny tables, eliminates repeated queries). */
    suspend fun loadSnapshot(db: AppDatabase, profileId: Long, prefs: AppPrefs): ParentalSnapshot {
        if (!prefs.parentalEnabled) return ParentalSnapshot(active = false)
        return ParentalSnapshot(
            active = true,
            blockedLive = blockedCategoryIds(db, profileId, prefs, "live"),
            blockedMovies = blockedCategoryIds(db, profileId, prefs, "movie"),
            blockedSeries = blockedCategoryIds(db, profileId, prefs, "series")
        )
    }

    suspend fun blockedCategoryIds(db: AppDatabase, profileId: Long, prefs: AppPrefs, kind: String): Set<String> {
        if (!prefs.parentalEnabled) return emptySet()
        val out = HashSet<String>(userBlockedIds(prefs, kind))
        when (kind) {
            "live" -> db.liveDao().categories(profileId).forEach { if (it.restricted) out.add(it.categoryId) }
            "movie" -> db.movieDao().categories(profileId).forEach { if (it.restricted) out.add(it.categoryId) }
            "series" -> db.seriesDao().categories(profileId).forEach { if (it.restricted) out.add(it.categoryId) }
        }
        return out
    }

    /** Fast non-correlated recent movies query using a preloaded [ParentalSnapshot]. */
    suspend fun recentMovies(
        db: AppDatabase,
        profileId: Long,
        limit: Int,
        snapshot: ParentalSnapshot
    ): List<MovieStreamEntity> {
        if (!snapshot.active) return db.movieDao().recentAll(profileId, limit)
        val blocked = snapshot.blockedMovies
        return when {
            blocked.isEmpty() -> db.movieDao().recentAllNonAdult(profileId, limit)
            blocked.size <= SQL_BATCH_SIZE -> db.movieDao().recentAllExcludingCategories(profileId, limit, blocked.toList())
            else -> {
                val out = ArrayList<MovieStreamEntity>(limit)
                var offset = 0
                while (out.size < limit) {
                    val page = db.movieDao().recentAllNonAdultPage(profileId, FALLBACK_PAGE_SIZE, offset)
                    if (page.isEmpty()) break
                    for (m in page) {
                        if (!blocked.contains(m.categoryId)) {
                            out.add(m)
                            if (out.size >= limit) break
                        }
                    }
                    offset += page.size
                    if (page.size < FALLBACK_PAGE_SIZE) break
                }
                out
            }
        }
    }

    /** Fast non-correlated recent series query using a preloaded [ParentalSnapshot]. */
    suspend fun recentSeries(
        db: AppDatabase,
        profileId: Long,
        limit: Int,
        snapshot: ParentalSnapshot
    ): List<SeriesStreamEntity> {
        if (!snapshot.active) return db.seriesDao().recentAll(profileId, limit)
        val blocked = snapshot.blockedSeries
        return when {
            blocked.isEmpty() -> db.seriesDao().recentAllNonAdult(profileId, limit)
            blocked.size <= SQL_BATCH_SIZE -> db.seriesDao().recentAllExcludingCategories(profileId, limit, blocked.toList())
            else -> {
                val out = ArrayList<SeriesStreamEntity>(limit)
                var offset = 0
                while (out.size < limit) {
                    val page = db.seriesDao().recentAllNonAdultPage(profileId, FALLBACK_PAGE_SIZE, offset)
                    if (page.isEmpty()) break
                    for (s in page) {
                        if (!blocked.contains(s.categoryId)) {
                            out.add(s)
                            if (out.size >= limit) break
                        }
                    }
                    offset += page.size
                    if (page.size < FALLBACK_PAGE_SIZE) break
                }
                out
            }
        }
    }

    private suspend fun fetchLiveMap(db: AppDatabase, profileId: Long, ids: List<String>): Map<String, LiveStreamEntity> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, LiveStreamEntity>(ids.size)
        for (chunk in ids.chunked(SQL_BATCH_SIZE)) {
            for (row in db.liveDao().byStreamIds(profileId, chunk)) {
                val prev = out[row.streamId]
                if (prev == null || (!prev.isAdult && row.isAdult)) out[row.streamId] = row
            }
        }
        return out
    }

    private suspend fun fetchMovieMap(db: AppDatabase, profileId: Long, ids: List<String>): Map<String, MovieStreamEntity> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, MovieStreamEntity>(ids.size)
        for (chunk in ids.chunked(SQL_BATCH_SIZE)) {
            for (row in db.movieDao().byStreamIds(profileId, chunk)) {
                val prev = out[row.streamId]
                if (prev == null || (!prev.isAdult && row.isAdult)) out[row.streamId] = row
            }
        }
        return out
    }

    private suspend fun fetchSeriesMap(db: AppDatabase, profileId: Long, ids: List<String>): Map<String, SeriesStreamEntity> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, SeriesStreamEntity>(ids.size)
        for (chunk in ids.chunked(SQL_BATCH_SIZE)) {
            for (row in db.seriesDao().bySeriesIds(profileId, chunk)) {
                val prev = out[row.seriesId]
                if (prev == null || (!prev.isAdult && row.isAdult)) out[row.seriesId] = row
            }
        }
        return out
    }

    suspend fun isLiveBlocked(db: AppDatabase, profileId: Long, prefs: AppPrefs, stream: LiveStreamEntity): Boolean {
        if (!prefs.parentalEnabled) return false
        if (stream.isAdult) return true
        return blockedCategoryIds(db, profileId, prefs, "live").contains(stream.categoryId)
    }

    suspend fun isMovieBlocked(db: AppDatabase, profileId: Long, prefs: AppPrefs, movie: MovieStreamEntity): Boolean {
        if (!prefs.parentalEnabled) return false
        if (movie.isAdult) return true
        return blockedCategoryIds(db, profileId, prefs, "movie").contains(movie.categoryId)
    }

    suspend fun isSeriesBlocked(db: AppDatabase, profileId: Long, prefs: AppPrefs, series: SeriesStreamEntity): Boolean {
        if (!prefs.parentalEnabled) return false
        if (series.isAdult) return true
        return blockedCategoryIds(db, profileId, prefs, "series").contains(series.categoryId)
    }

    suspend fun isStreamIdBlocked(
        db: AppDatabase,
        profileId: Long,
        prefs: AppPrefs,
        kind: String,
        streamId: String,
        fallbackCategoryId: String = "",
        seriesId: String = ""
    ): Boolean {
        if (!prefs.parentalEnabled) return false
        return when (kind) {
            "live" -> {
                val blocked = blockedCategoryIds(db, profileId, prefs, "live")
                val s = db.liveDao().byStreamId(profileId, streamId)
                if (s != null) s.isAdult || blocked.contains(s.categoryId)
                else fallbackCategoryId.isNotBlank() && blocked.contains(fallbackCategoryId)
            }
            "movie" -> {
                val blocked = blockedCategoryIds(db, profileId, prefs, "movie")
                val m = db.movieDao().byStreamId(profileId, streamId)
                if (m != null) m.isAdult || blocked.contains(m.categoryId)
                else fallbackCategoryId.isNotBlank() && blocked.contains(fallbackCategoryId)
            }
            else -> {
                val blocked = blockedCategoryIds(db, profileId, prefs, "series")
                val targetSeriesId = seriesId.ifBlank { streamId }
                val s = db.seriesDao().bySeriesId(profileId, targetSeriesId)
                if (s != null) s.isAdult || blocked.contains(s.categoryId)
                else fallbackCategoryId.isNotBlank() && blocked.contains(fallbackCategoryId)
            }
        }
    }

    suspend fun filterContinue(
        db: AppDatabase,
        profileId: Long,
        prefs: AppPrefs,
        items: List<ContinueWatchingEntity>,
        snapshot: ParentalSnapshot? = null
    ): List<ContinueWatchingEntity> {
        if (!prefs.parentalEnabled || items.isEmpty()) return items
        return filterContinueWithSeriesMeta(db, profileId, prefs, items, snapshot).first
    }

    /**
     * Batched continue-watching filter that also returns the resolved [SeriesStreamEntity] metadata
     * for visible episode entries so callers never issue duplicate per-series lookups.
     */
    suspend fun filterContinueWithSeriesMeta(
        db: AppDatabase,
        profileId: Long,
        prefs: AppPrefs,
        items: List<ContinueWatchingEntity>,
        snapshot: ParentalSnapshot? = null
    ): Pair<List<ContinueWatchingEntity>, Map<String, SeriesStreamEntity>> {
        if (items.isEmpty()) return emptyList<ContinueWatchingEntity>() to emptyMap()
        val seriesIds = items.asSequence()
            .filter { it.kind != "movie" }
            .map { it.seriesId.ifBlank { it.streamId } }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        val seriesMap = fetchSeriesMap(db, profileId, seriesIds)
        if (!prefs.parentalEnabled) {
            val meta = if (seriesMap.isEmpty()) {
                emptyMap()
            } else {
                val ids = items.asSequence()
                    .filter { it.kind == "episode" && it.seriesId.isNotBlank() }
                    .map { it.seriesId }
                    .toSet()
                seriesMap.filterKeys { it in ids }
            }
            return items to meta
        }
        val blockedMovies = snapshot?.blockedMovies ?: blockedCategoryIds(db, profileId, prefs, "movie")
        val blockedSeries = snapshot?.blockedSeries ?: blockedCategoryIds(db, profileId, prefs, "series")
        val movieIds = items.asSequence()
            .filter { it.kind == "movie" }
            .map { it.streamId }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        val movieMap = fetchMovieMap(db, profileId, movieIds)
        val out = ArrayList<ContinueWatchingEntity>(items.size)
        for (item in items) {
            val blocked = if (item.kind == "movie") {
                val m = movieMap[item.streamId]
                (m?.isAdult == true) || blockedMovies.contains(m?.categoryId ?: item.categoryId)
            } else {
                val sid = item.seriesId.ifBlank { item.streamId }
                val s = seriesMap[sid]
                (s?.isAdult == true) || blockedSeries.contains(s?.categoryId ?: item.categoryId)
            }
            if (!blocked) out.add(item)
        }
        val visibleMeta = if (seriesMap.isEmpty()) {
            emptyMap()
        } else {
            val visibleIds = out.asSequence()
                .filter { it.kind == "episode" && it.seriesId.isNotBlank() }
                .map { it.seriesId }
                .toSet()
            seriesMap.filterKeys { it in visibleIds }
        }
        return out to visibleMeta
    }

    suspend fun filterFavorites(
        db: AppDatabase,
        profileId: Long,
        prefs: AppPrefs,
        items: List<FavoriteEntity>,
        snapshot: ParentalSnapshot? = null
    ): List<FavoriteEntity> {
        if (!prefs.parentalEnabled || items.isEmpty()) return items
        val liveIds = items.asSequence().filter { it.kind == "live" }.map { it.streamId }.filter { it.isNotBlank() }.distinct().toList()
        val movieIds = items.asSequence().filter { it.kind == "movie" }.map { it.streamId }.filter { it.isNotBlank() }.distinct().toList()
        val seriesIds = items.asSequence().filter { it.kind != "live" && it.kind != "movie" }.map { it.streamId }.filter { it.isNotBlank() }.distinct().toList()
        val blockedLive = if (liveIds.isEmpty()) emptySet() else (snapshot?.blockedLive ?: blockedCategoryIds(db, profileId, prefs, "live"))
        val blockedMovies = if (movieIds.isEmpty()) emptySet() else (snapshot?.blockedMovies ?: blockedCategoryIds(db, profileId, prefs, "movie"))
        val blockedSeries = if (seriesIds.isEmpty()) emptySet() else (snapshot?.blockedSeries ?: blockedCategoryIds(db, profileId, prefs, "series"))
        val liveMap = fetchLiveMap(db, profileId, liveIds)
        val movieMap = fetchMovieMap(db, profileId, movieIds)
        val seriesMap = fetchSeriesMap(db, profileId, seriesIds)
        val out = ArrayList<FavoriteEntity>(items.size)
        for (fav in items) {
            val blocked = when (fav.kind) {
                "live" -> {
                    val s = liveMap[fav.streamId]
                    (s?.isAdult == true) || blockedLive.contains(s?.categoryId ?: fav.categoryId)
                }
                "movie" -> {
                    val m = movieMap[fav.streamId]
                    (m?.isAdult == true) || blockedMovies.contains(m?.categoryId ?: fav.categoryId)
                }
                else -> {
                    val s = seriesMap[fav.streamId]
                    (s?.isAdult == true) || blockedSeries.contains(s?.categoryId ?: fav.categoryId)
                }
            }
            if (!blocked) out.add(fav)
        }
        return out
    }

    suspend fun filterRecentLive(
        db: AppDatabase,
        profileId: Long,
        prefs: AppPrefs,
        items: List<RecentLiveEntity>,
        snapshot: ParentalSnapshot? = null
    ): List<RecentLiveEntity> {
        if (!prefs.parentalEnabled || items.isEmpty()) return items
        val blockedLive = snapshot?.blockedLive ?: blockedCategoryIds(db, profileId, prefs, "live")
        val ids = items.asSequence().map { it.streamId }.filter { it.isNotBlank() }.distinct().toList()
        val liveMap = fetchLiveMap(db, profileId, ids)
        return items.filter { r ->
            val s = liveMap[r.streamId]
            val adult = s?.isAdult == true
            val cat = s?.categoryId ?: r.categoryId
            !adult && !blockedLive.contains(cat)
        }
    }

    suspend fun filterReminders(
        db: AppDatabase,
        profileId: Long,
        prefs: AppPrefs,
        items: List<ReminderEntity>,
        snapshot: ParentalSnapshot? = null
    ): List<ReminderEntity> {
        if (!prefs.parentalEnabled || items.isEmpty()) return items
        val blockedLive = snapshot?.blockedLive ?: blockedCategoryIds(db, profileId, prefs, "live")
        val ids = items.asSequence().map { it.streamId }.filter { it.isNotBlank() }.distinct().toList()
        val liveMap = fetchLiveMap(db, profileId, ids)
        return items.filter { rem ->
            val s = if (rem.streamId.isNotBlank()) liveMap[rem.streamId] else null
            if (s != null) !s.isAdult && !blockedLive.contains(s.categoryId) else true
        }
    }
}
