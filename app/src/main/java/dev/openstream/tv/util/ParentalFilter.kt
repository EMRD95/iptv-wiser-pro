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
        items: List<ContinueWatchingEntity>
    ): List<ContinueWatchingEntity> {
        if (!prefs.parentalEnabled || items.isEmpty()) return items
        val blockedMovies = blockedCategoryIds(db, profileId, prefs, "movie")
        val blockedSeries = blockedCategoryIds(db, profileId, prefs, "series")
        val out = ArrayList<ContinueWatchingEntity>(items.size)
        for (item in items) {
            val blocked = if (item.kind == "movie") {
                val m = db.movieDao().byStreamId(profileId, item.streamId)
                (m?.isAdult == true) || blockedMovies.contains(m?.categoryId ?: item.categoryId)
            } else {
                val sid = item.seriesId.ifBlank { item.streamId }
                val s = db.seriesDao().bySeriesId(profileId, sid)
                (s?.isAdult == true) || blockedSeries.contains(s?.categoryId ?: item.categoryId)
            }
            if (!blocked) out.add(item)
        }
        return out
    }

    suspend fun filterFavorites(
        db: AppDatabase,
        profileId: Long,
        prefs: AppPrefs,
        items: List<FavoriteEntity>
    ): List<FavoriteEntity> {
        if (!prefs.parentalEnabled || items.isEmpty()) return items
        val blockedLive = blockedCategoryIds(db, profileId, prefs, "live")
        val blockedMovies = blockedCategoryIds(db, profileId, prefs, "movie")
        val blockedSeries = blockedCategoryIds(db, profileId, prefs, "series")
        val out = ArrayList<FavoriteEntity>(items.size)
        for (fav in items) {
            val blocked = when (fav.kind) {
                "live" -> {
                    val s = db.liveDao().byStreamId(profileId, fav.streamId)
                    (s?.isAdult == true) || blockedLive.contains(s?.categoryId ?: fav.categoryId)
                }
                "movie" -> {
                    val m = db.movieDao().byStreamId(profileId, fav.streamId)
                    (m?.isAdult == true) || blockedMovies.contains(m?.categoryId ?: fav.categoryId)
                }
                else -> {
                    val s = db.seriesDao().bySeriesId(profileId, fav.streamId)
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
        items: List<RecentLiveEntity>
    ): List<RecentLiveEntity> {
        if (!prefs.parentalEnabled || items.isEmpty()) return items
        val blockedLive = blockedCategoryIds(db, profileId, prefs, "live")
        return items.filter { r ->
            val s = db.liveDao().byStreamId(profileId, r.streamId)
            val adult = s?.isAdult == true
            val cat = s?.categoryId ?: r.categoryId
            !adult && !blockedLive.contains(cat)
        }
    }

    suspend fun filterReminders(
        db: AppDatabase,
        profileId: Long,
        prefs: AppPrefs,
        items: List<ReminderEntity>
    ): List<ReminderEntity> {
        if (!prefs.parentalEnabled || items.isEmpty()) return items
        val blockedLive = blockedCategoryIds(db, profileId, prefs, "live")
        return items.filter { rem ->
            val s = if (rem.streamId.isNotBlank()) db.liveDao().byStreamId(profileId, rem.streamId) else null
            if (s != null) !s.isAdult && !blockedLive.contains(s.categoryId) else true
        }
    }
}
