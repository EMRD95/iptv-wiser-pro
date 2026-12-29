package dev.openstream.tv.data.prefs

import android.content.Context
import android.content.SharedPreferences

/** Typed wrapper around the app's SharedPreferences. */
class AppPrefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("openstream_settings", Context.MODE_PRIVATE)

    var activeProfileId: Long
        get() = sp.getLong(KEY_ACTIVE_PROFILE, 0L)
        set(v) = sp.edit().putLong(KEY_ACTIVE_PROFILE, v).apply()

    var playerLive: String
        get() = sp.getString("player_live", "auto") ?: "auto"
        set(v) = sp.edit().putString("player_live", v).apply()

    var playerMovies: String
        get() = sp.getString("player_movies", "auto") ?: "auto"
        set(v) = sp.edit().putString("player_movies", v).apply()

    var playerSeries: String
        get() = sp.getString("player_series", "auto") ?: "auto"
        set(v) = sp.edit().putString("player_series", v).apply()

    /** Verify TLS certificates in the mpv engine (off by default: IPTV panels often use self-signed certs). */
    var tlsVerify: Boolean
        get() = sp.getBoolean("tls_verify", false)
        set(v) = sp.edit().putBoolean("tls_verify", v).apply()

    /** Buffer size in milliseconds. */
    var bufferMs: Int
        get() = sp.getInt("buffer_ms", 15_000)
        set(v) = sp.edit().putInt("buffer_ms", v.coerceIn(2_000, 120_000)).apply()

    /** auto | fit | fill | zoom | 16:9 | 4:3 */
    var aspectRatio: String
        get() = sp.getString("aspect", "auto") ?: "auto"
        set(v) = sp.edit().putString("aspect", v).apply()

    var subtitleSizeSp: Int
        get() = sp.getInt("subtitle_sp", 16)
        set(v) = sp.edit().putInt("subtitle_sp", v.coerceIn(8, 40)).apply()

    /** translucent | solid | outline */
    var subtitleBgMode: String
        get() = sp.getString("subtitle_bg_mode", "translucent") ?: "translucent"
        set(v) = sp.edit().putString("subtitle_bg_mode", v).apply()

    /** white | yellow */
    var subtitleColor: String
        get() = sp.getString("subtitle_color", "white") ?: "white"
        set(v) = sp.edit().putString("subtitle_color", v).apply()

    var subtitleLanguage: String
        get() = sp.getString("subtitle_lang", "") ?: ""
        set(v) = sp.edit().putString("subtitle_lang", v).apply()

    var playbackSpeed: Float
        get() = sp.getFloat("playback_speed", 1.0f)
        set(v) = sp.edit().putFloat("playback_speed", v).apply()

    var epgDaysPast: Int
        get() = sp.getInt("epg_days_past", 3)
        set(v) = sp.edit().putInt("epg_days_past", v.coerceIn(0, 14)).apply()

    var epgDaysFuture: Int
        get() = sp.getInt("epg_days_future", 7)
        set(v) = sp.edit().putInt("epg_days_future", v.coerceIn(1, 14)).apply()

    var epgUrlOverride: String
        get() = sp.getString("epg_url", "") ?: ""
        set(v) = sp.edit().putString("epg_url", v).apply()

    var parentalEnabled: Boolean
        get() = sp.getBoolean("parental_enabled", false)
        set(v) = sp.edit().putBoolean("parental_enabled", v).apply()

    var pin: String
        get() = sp.getString("parental_pin", "") ?: ""
        set(v) = sp.edit().putString("parental_pin", v).apply()

    var restrictedCategories: Set<String>
        get() = sp.getStringSet("restricted_categories", emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("restricted_categories", v).apply()

    var showRestrictedCategories: Boolean
        get() = sp.getBoolean("show_restricted", false)
        set(v) = sp.edit().putBoolean("show_restricted", v).apply()

    var showEpgInList: Boolean
        get() = sp.getBoolean("epg_in_list", true)
        set(v) = sp.edit().putBoolean("epg_in_list", v).apply()

    var hideLiveWithoutEpg: Boolean
        get() = sp.getBoolean("hide_live_no_epg", false)
        set(v) = sp.edit().putBoolean("hide_live_no_epg", v).apply()

    var backgroundUpdate: Boolean
        get() = sp.getBoolean("bg_update", true)
        set(v) = sp.edit().putBoolean("bg_update", v).apply()

    var backgroundIntervalHours: Int
        get() = sp.getInt("bg_interval", 12)
        set(v) = sp.edit().putInt("bg_interval", v.coerceIn(1, 168)).apply()

    var autoClearCache: Boolean
        get() = sp.getBoolean("auto_clear_cache", false)
        set(v) = sp.edit().putBoolean("auto_clear_cache", v).apply()

    var userAgent: String
        get() = sp.getString("user_agent", "") ?: ""
        set(v) = sp.edit().putString("user_agent", v).apply()

    var liveSort: String
        get() = sp.getString("live_sort", "default") ?: "default"
        set(v) = sp.edit().putString("live_sort", v).apply()

    var movieSort: String
        get() = sp.getString("movie_sort", "name") ?: "name"
        set(v) = sp.edit().putString("movie_sort", v).apply()

    var seriesSort: String
        get() = sp.getString("series_sort", "name") ?: "name"
        set(v) = sp.edit().putString("series_sort", v).apply()

    /** Movies/Series home layout: false = categories with pictures, true = text-only category list. */
    var movieListMode: Boolean
        get() = sp.getBoolean("movie_list_mode", false)
        set(v) = sp.edit().putBoolean("movie_list_mode", v).apply()

    var seriesListMode: Boolean
        get() = sp.getBoolean("series_list_mode", false)
        set(v) = sp.edit().putBoolean("series_list_mode", v).apply()

    var lastSyncAt: Long
        get() = sp.getLong("last_sync_at", 0L)
        set(v) = sp.edit().putLong("last_sync_at", v).apply()

    var lastEpgSyncAt: Long
        get() = sp.getLong("last_epg_sync_at", 0L)
        set(v) = sp.edit().putLong("last_epg_sync_at", v).apply()

    var firstRunDone: Boolean
        get() = sp.getBoolean("first_run_done", false)
        set(v) = sp.edit().putBoolean("first_run_done", v).apply()

    var reminderMinutesBefore: Int
        get() = sp.getInt("reminder_minutes", 5)
        set(v) = sp.edit().putInt("reminder_minutes", v.coerceIn(1, 60)).apply()

    // ---- Category manager snapshots ---------------------------------------

    fun getCategoryDefaultOrder(profileId: Long, kind: String): List<String> {
        val raw = sp.getString("cat_provider_order_${profileId}_$kind", null) ?: return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            List(arr.length()) { arr.getString(it) }
        }.getOrDefault(emptyList())
    }

    fun saveCategoryDefaultOrder(profileId: Long, kind: String, ids: List<String>) {
        if (ids.isEmpty()) return
        val arr = org.json.JSONArray()
        ids.forEach { arr.put(it) }
        sp.edit()
            .putString("cat_provider_order_${profileId}_$kind", arr.toString())
            .remove("cat_default_order_${profileId}_$kind")
            .apply()
    }

    fun getCategoryHiddenBackup(profileId: Long, kind: String): Set<String>? {
        val raw = sp.getString("cat_hidden_backup_${profileId}_$kind", null) ?: return null
        return runCatching {
            val arr = org.json.JSONArray(raw)
            val out = HashSet<String>(arr.length())
            for (i in 0 until arr.length()) out.add(arr.getString(i))
            out
        }.getOrNull()
    }

    fun saveCategoryHiddenBackup(profileId: Long, kind: String, hiddenIds: Set<String>) {
        val arr = org.json.JSONArray()
        hiddenIds.forEach { arr.put(it) }
        sp.edit().putString("cat_hidden_backup_${profileId}_$kind", arr.toString()).apply()
    }

    fun clearCategoryHiddenBackup(profileId: Long, kind: String) {
        sp.edit().remove("cat_hidden_backup_${profileId}_$kind").apply()
    }

    // ---- TMDB metadata ----------------------------------------------------

    var tmdbEnabled: Boolean
        get() = sp.getBoolean("tmdb_enabled", false)
        set(v) = sp.edit().putBoolean("tmdb_enabled", v).apply()

    var tmdbApiKey: String
        get() = sp.getString("tmdb_api_key", "") ?: ""
        set(v) = sp.edit().putString("tmdb_api_key", v).apply()

    var tmdbBaseUrl: String
        get() = sp.getString("tmdb_base_url", "") ?: ""
        set(v) = sp.edit().putString("tmdb_base_url", v).apply()

    var tmdbKeyUrl: String
        get() = sp.getString("tmdb_key_url", "") ?: ""
        set(v) = sp.edit().putString("tmdb_key_url", v).apply()

    var tmdbLanguage: String
        get() = sp.getString("tmdb_language", "") ?: ""
        set(v) = sp.edit().putString("tmdb_language", v).apply()

    var tmdbKeyCached: String
        get() = sp.getString("tmdb_key_cached", "") ?: ""
        set(v) = sp.edit().putString("tmdb_key_cached", v).apply()

    var tmdbKeyCachedAt: Long
        get() = sp.getLong("tmdb_key_cached_at", 0L)
        set(v) = sp.edit().putLong("tmdb_key_cached_at", v).apply()

    var appLanguage: String
        get() = sp.getString("app_language", "") ?: ""
        set(v) = sp.edit().putString("app_language", v).apply()

    companion object {
        private const val KEY_ACTIVE_PROFILE = "active_profile_id"
    }
}
