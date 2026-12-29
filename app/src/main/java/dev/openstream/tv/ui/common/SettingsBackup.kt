package dev.openstream.tv.ui.common

import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.prefs.AppPrefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local JSON export/import of non-sensitive user preferences and favorites so users can migrate
 * setups between smartphone and Android TV without exposing credentials or API keys.
 */
object SettingsBackup {

    data class ImportResult(val settingsCount: Int, val favoritesCount: Int)

    fun exportJson(prefs: AppPrefs, favorites: List<FavoriteEntity>): String {
        val root = JSONObject()
        root.put("version", 1)
        val settings = JSONObject().apply {
            put("player_live", prefs.playerLive)
            put("player_movies", prefs.playerMovies)
            put("player_series", prefs.playerSeries)
            put("buffer_ms", prefs.bufferMs)
            put("aspect_ratio", prefs.aspectRatio)
            put("subtitle_size_sp", prefs.subtitleSizeSp)
            put("subtitle_bg_mode", prefs.subtitleBgMode)
            put("subtitle_color", prefs.subtitleColor)
            put("subtitle_language", prefs.subtitleLanguage)
            put("playback_speed", prefs.playbackSpeed.toDouble())
            put("epg_days_past", prefs.epgDaysPast)
            put("epg_days_future", prefs.epgDaysFuture)
            put("show_epg_in_list", prefs.showEpgInList)
            put("hide_live_without_epg", prefs.hideLiveWithoutEpg)
            put("background_update", prefs.backgroundUpdate)
            put("background_interval_hours", prefs.backgroundIntervalHours)
            put("auto_clear_cache", prefs.autoClearCache)
            put("live_sort", prefs.liveSort)
            put("movie_sort", prefs.movieSort)
            put("series_sort", prefs.seriesSort)
            put("movie_list_mode", prefs.movieListMode)
            put("series_list_mode", prefs.seriesListMode)
            put("parental_enabled", prefs.parentalEnabled)
            put("show_restricted", prefs.showRestrictedCategories)
            put("restricted_categories", JSONArray(prefs.restrictedCategories.toList()))
            put("app_language", prefs.appLanguage)
        }
        root.put("settings", settings)
        val favArr = JSONArray()
        favorites.forEach { f ->
            favArr.put(
                JSONObject().apply {
                    put("kind", f.kind)
                    put("streamId", f.streamId)
                    put("name", f.name)
                    put("icon", f.icon)
                    put("categoryId", f.categoryId)
                }
            )
        }
        root.put("favorites", favArr)
        return root.toString(2)
    }

    fun parseFavorites(rawJson: String, profileId: Long): List<FavoriteEntity> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("favorites") ?: return emptyList()
        val out = ArrayList<FavoriteEntity>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val kind = o.optString("kind")
            val streamId = o.optString("streamId")
            if (kind.isBlank() || streamId.isBlank()) continue
            out.add(
                FavoriteEntity(
                    profileId = profileId,
                    kind = kind,
                    streamId = streamId,
                    name = o.optString("name"),
                    icon = o.optString("icon"),
                    categoryId = o.optString("categoryId")
                )
            )
        }
        return out
    }

    fun applySettings(rawJson: String, prefs: AppPrefs): Int {
        val root = JSONObject(rawJson)
        val s = root.optJSONObject("settings") ?: return 0
        var count = 0
        fun str(key: String, apply: (String) -> Unit) {
            if (s.has(key) && !s.isNull(key)) { apply(s.optString(key)); count++ }
        }
        fun bool(key: String, apply: (Boolean) -> Unit) {
            if (s.has(key) && !s.isNull(key)) { apply(s.optBoolean(key)); count++ }
        }
        fun intVal(key: String, apply: (Int) -> Unit) {
            if (s.has(key) && !s.isNull(key)) { apply(s.optInt(key)); count++ }
        }
        str("player_live") { if (it == "auto" || it == "mpv" || it == "exo") prefs.playerLive = it }
        str("player_movies") { if (it == "auto" || it == "mpv" || it == "exo") prefs.playerMovies = it }
        str("player_series") { if (it == "auto" || it == "mpv" || it == "exo") prefs.playerSeries = it }
        intVal("buffer_ms") { prefs.bufferMs = it }
        str("aspect_ratio") { prefs.aspectRatio = it }
        intVal("subtitle_size_sp") { prefs.subtitleSizeSp = it }
        str("subtitle_bg_mode") { prefs.subtitleBgMode = it }
        str("subtitle_color") { prefs.subtitleColor = it }
        str("subtitle_language") { prefs.subtitleLanguage = it }
        if (s.has("playback_speed") && !s.isNull("playback_speed")) {
            prefs.playbackSpeed = s.optDouble("playback_speed", 1.0).toFloat().coerceIn(0.5f, 2.0f)
            count++
        }
        intVal("epg_days_past") { prefs.epgDaysPast = it }
        intVal("epg_days_future") { prefs.epgDaysFuture = it }
        bool("show_epg_in_list") { prefs.showEpgInList = it }
        bool("hide_live_without_epg") { prefs.hideLiveWithoutEpg = it }
        bool("background_update") { prefs.backgroundUpdate = it }
        intVal("background_interval_hours") { prefs.backgroundIntervalHours = it }
        bool("auto_clear_cache") { prefs.autoClearCache = it }
        str("live_sort") { prefs.liveSort = it }
        str("movie_sort") { prefs.movieSort = it }
        str("series_sort") { prefs.seriesSort = it }
        bool("movie_list_mode") { prefs.movieListMode = it }
        bool("series_list_mode") { prefs.seriesListMode = it }
        bool("parental_enabled") { prefs.parentalEnabled = it }
        bool("show_restricted") { prefs.showRestrictedCategories = it }
        s.optJSONArray("restricted_categories")?.let { arr ->
            val set = LinkedHashSet<String>()
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { set.add(it) }
            prefs.restrictedCategories = set
            count++
        }
        str("app_language") { prefs.appLanguage = it }
        return count
    }
}
