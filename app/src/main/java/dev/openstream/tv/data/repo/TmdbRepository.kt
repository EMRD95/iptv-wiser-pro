package dev.openstream.tv.data.repo

import android.content.Context
import dev.openstream.tv.data.api.TmdbClient
import dev.openstream.tv.data.api.TmdbMatcher
import dev.openstream.tv.data.api.TmdbMeta
import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.db.TmdbCacheEntity
import dev.openstream.tv.data.prefs.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * TMDB metadata enrichment.
 *
 * Three credential tiers, in the spirit of other open-source IPTV players:
 *  1. the user's own TMDB v3 API key (or v4 read access token),
 *  2. a self-hosted base URL (a proxy / Cloudflare Worker that injects its own key),
 *  3. an optional "key server" URL returning `{"v":1,"key":"…"}` (so a fork can rotate its key
 *     without shipping it in the APK).
 *
 * Results are cached in Room (30 days, negative matches included) so the details screen is instant
 * offline and TMDB is only asked once per title.
 */
class TmdbRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val prefs: AppPrefs
) {
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private var lastRequestAt = 0L

    companion object {
        const val CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000
        const val NEGATIVE_TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val KEY_FILE_TTL_MS = 6L * 60 * 60 * 1000
        private const val MIN_REQUEST_GAP_MS = 250L
    }

    fun isEnabled(): Boolean = prefs.tmdbEnabled

    fun isConfigured(): Boolean {
        if (!prefs.tmdbEnabled) return false
        val base = prefs.tmdbBaseUrl.trim()
        val customBase = base.isNotBlank() && base.trimEnd('/') != TmdbClient.DEFAULT_BASE
        return prefs.tmdbApiKey.isNotBlank() || customBase || prefs.tmdbKeyUrl.isNotBlank()
    }

    fun effectiveLanguage(): String {
        val configured = prefs.tmdbLanguage.trim()
        if (configured.isNotBlank()) return configured
        val locale = Locale.getDefault()
        val lang = locale.language.ifBlank { "en" }
        val region = locale.country
        return if (region.isBlank()) "$lang-US" else "$lang-$region"
    }

    private fun baseUrl(): String {
        val configured = prefs.tmdbBaseUrl.trim().trimEnd('/')
        return configured.ifBlank { TmdbClient.DEFAULT_BASE }
    }

    private fun fetchKeyFile(url: String): String? {
        return try {
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val o = JSONObject(body)
                val key = o.optString("key").trim()
                if (o.optInt("v", 0) == 1 && key.isNotEmpty() && key.all { it.isLetterOrDigit() }) key else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun credential(): String {
        val direct = prefs.tmdbApiKey.trim()
        if (direct.isNotBlank()) return direct
        val keyUrl = prefs.tmdbKeyUrl.trim()
        if (keyUrl.isBlank()) return ""
        val cached = prefs.tmdbKeyCached
        val fresh = cached.isNotBlank() && System.currentTimeMillis() - prefs.tmdbKeyCachedAt < KEY_FILE_TTL_MS
        if (fresh) return cached
        val fetched = withContext(Dispatchers.IO) { fetchKeyFile(keyUrl) }
        if (fetched != null) {
            prefs.tmdbKeyCached = fetched
            prefs.tmdbKeyCachedAt = System.currentTimeMillis()
            return fetched
        }
        return cached
    }

    /** A usable client, or null when TMDB is disabled / has no usable credential. */
    suspend fun client(): TmdbClient? {
        if (!prefs.tmdbEnabled) return null
        val base = baseUrl()
        val cred = credential()
        val customBase = base != TmdbClient.DEFAULT_BASE
        if (cred.isBlank() && !customBase) return null
        return TmdbClient(base, cred, effectiveLanguage())
    }

    private fun throttle() {
        val now = System.currentTimeMillis()
        val wait = MIN_REQUEST_GAP_MS - (now - lastRequestAt)
        if (wait > 0) {
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
            }
        }
        lastRequestAt = System.currentTimeMillis()
    }

    /**
     * Resolve TMDB metadata for a provider item.
     *
     * @param kind "movie" or "series"
     * @param itemId provider id (stream id / series id) used as cache key
     * @param name provider title (may include a year and quality tags)
     * @param tmdbIdHint the provider's `tmdb_id` field when present
     */
    suspend fun resolve(kind: String, itemId: String, name: String, tmdbIdHint: String? = null): TmdbMeta? =
        withContext(Dispatchers.IO) {
            if (!prefs.tmdbEnabled) return@withContext null
            val cacheKey = "meta:$kind:$itemId"
            val cached = db.tmdbDao().get(cacheKey)
            if (cached != null) {
                val ttl = if (cached.json.contains("\"tmdbId\":0")) NEGATIVE_TTL_MS else CACHE_TTL_MS
                if (System.currentTimeMillis() - cached.updatedAt < ttl) {
                    return@withContext TmdbMeta.fromJson(cached.json)?.takeIf { it.tmdbId > 0 }
                }
            }

            val c = client() ?: return@withContext null
            val isMovie = kind == "movie"

            var meta: TmdbMeta? = null
            val hint = tmdbIdHint?.toIntOrNull()?.takeIf { it > 0 }
            if (hint != null) {
                throttle()
                meta = if (isMovie) c.movieDetails(hint) else c.tvDetails(hint)
            }

            if (meta == null) {
                val year = TmdbMatcher.extractYear(name)
                val query = TmdbMatcher.normalizeTitle(name).ifBlank { name }
                throttle()
                val results = if (isMovie) c.searchMovie(query, year) else c.searchTv(query, year)
                var hit = if (results != null) TmdbMatcher.best(results, name, year) else null
                // Second chance: retry without the year filter (some panels prepend it to the title).
                if (hit == null && year != null) {
                    throttle()
                    val retry = if (isMovie) c.searchMovie(query, null) else c.searchTv(query, null)
                    hit = if (retry != null) TmdbMatcher.best(retry, name, null) else null
                }
                if (hit != null) {
                    throttle()
                    meta = if (isMovie) c.movieDetails(hit.id) else c.tvDetails(hit.id)
                    if (meta == null && hit.overview.isNotBlank()) {
                        meta = TmdbMeta(
                            tmdbId = hit.id,
                            title = hit.title,
                            year = hit.year,
                            overview = hit.overview,
                            posterPath = hit.posterPath
                        )
                    }
                }
            }

            // Cache both hits and misses (a miss avoids hammering TMDB on every visit).
            db.tmdbDao().put(
                TmdbCacheEntity(
                    cacheKey = cacheKey,
                    json = (meta ?: TmdbMeta()).toJson(),
                    updatedAt = System.currentTimeMillis()
                )
            )
            meta?.takeIf { it.tmdbId > 0 }
        }

    /** Check that the configured base URL / credential works. */
    suspend fun test(): Result<String> = withContext(Dispatchers.IO) {
        if (!prefs.tmdbEnabled) {
            return@withContext Result.failure(IllegalStateException("disabled"))
        }
        val c = client() ?: return@withContext Result.failure(IllegalStateException("not_configured"))
        val count = c.ping() ?: return@withContext Result.failure(IllegalStateException("no_response"))
        Result.success("ok:$count")
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        db.tmdbDao().clearAll()
        prefs.tmdbKeyCached = ""
        prefs.tmdbKeyCachedAt = 0L
    }
}
