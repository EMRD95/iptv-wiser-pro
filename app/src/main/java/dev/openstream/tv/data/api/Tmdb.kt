package dev.openstream.tv.data.api

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------------------
// Models
// ---------------------------------------------------------------------------

data class TmdbSearchResult(
    val id: Int,
    val title: String,
    val originalTitle: String,
    val year: Int?,
    val popularity: Double,
    val posterPath: String?,
    val overview: String
)

data class TmdbMeta(
    val tmdbId: Int = 0,
    val title: String = "",
    val year: Int? = null,
    val overview: String = "",
    val genres: List<String> = emptyList(),
    val cast: List<String> = emptyList(),
    val director: String = "",
    val runtime: Int? = null,
    val rating: Double = 0.0,
    val votes: Int = 0,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val trailerKey: String? = null,
    val imdbId: String? = null,
    val tagline: String = "",
    val country: String = ""
) {
    fun toJson(): String = JSONObject().apply {
        put("tmdbId", tmdbId)
        put("title", title)
        put("year", year ?: JSONObject.NULL)
        put("overview", overview)
        put("genres", JSONArray(genres))
        put("cast", JSONArray(cast))
        put("director", director)
        put("runtime", runtime ?: JSONObject.NULL)
        put("rating", rating)
        put("votes", votes)
        put("posterPath", posterPath ?: JSONObject.NULL)
        put("backdropPath", backdropPath ?: JSONObject.NULL)
        put("trailerKey", trailerKey ?: JSONObject.NULL)
        put("imdbId", imdbId ?: JSONObject.NULL)
        put("tagline", tagline)
        put("country", country)
    }.toString()

    companion object {
        fun fromJson(text: String): TmdbMeta? = try {
            val o = JSONObject(text)
            TmdbMeta(
                tmdbId = o.optInt("tmdbId", 0),
                title = o.optString("title", ""),
                year = if (o.isNull("year")) null else o.optInt("year", 0).takeIf { it > 0 },
                overview = o.optString("overview", ""),
                genres = o.optJSONArray("genres")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList(),
                cast = o.optJSONArray("cast")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList(),
                director = o.optString("director", ""),
                runtime = if (o.isNull("runtime")) null else o.optInt("runtime", 0).takeIf { it > 0 },
                rating = o.optDouble("rating", 0.0),
                votes = o.optInt("votes", 0),
                posterPath = if (o.isNull("posterPath")) null else o.optString("posterPath").takeIf { it.isNotBlank() },
                backdropPath = if (o.isNull("backdropPath")) null else o.optString("backdropPath").takeIf { it.isNotBlank() },
                trailerKey = if (o.isNull("trailerKey")) null else o.optString("trailerKey").takeIf { it.isNotBlank() },
                imdbId = if (o.isNull("imdbId")) null else o.optString("imdbId").takeIf { it.isNotBlank() },
                tagline = o.optString("tagline", ""),
                country = o.optString("country", "")
            )
        } catch (e: Exception) {
            null
        }
    }
}

object TmdbImages {
    private const val BASE = "https://image.tmdb.org/t/p"

    fun poster(path: String?, size: String = "w342"): String = if (path.isNullOrBlank()) "" else "$BASE/$size$path"
    fun backdrop(path: String?, size: String = "w1280"): String = if (path.isNullOrBlank()) "" else "$BASE/$size$path"
    fun profile(path: String?, size: String = "w185"): String = if (path.isNullOrBlank()) "" else "$BASE/$size$path"
}

// ---------------------------------------------------------------------------
// Title normalisation & matching
// ---------------------------------------------------------------------------

object TmdbMatcher {
    private val YEAR_IN_BRACKETS = Regex("""[\(\[{]\s*((?:19|20)\d{2})\s*[\)\]}]""")
    private val YEAR_ANY = Regex("""\b((?:19|20)\d{2})\b""")
    private val QUALITY_TOKENS = setOf(
        "1080p", "720p", "480p", "2160p", "4k", "uhd", "hdr", "hdr10", "dv", "web-dl", "webdl", "webrip",
        "web", "dl", "bluray", "blu-ray", "brrip", "bdrip", "dvdrip", "hdtv", "hdrip", "x264", "x265", "h264",
        "h265", "hevc", "aac", "ac3", "eac3", "dts", "remux", "proper", "repack", "imax", "multi", "vf",
        "vff", "truefrench", "french", "dual", "subfrench", "cam", "ts", "hdts"
    )
    private val BRACKETED = Regex("""[\(\[{][^\)\]}]*[\)\]}]""")
    private val NON_ALNUM = Regex("""[^a-z0-9]+""")

    /** Lowercase, deaccented, quality-tag-free title used for comparisons. */
    fun normalizeTitle(input: String): String {
        // Bracketed groups usually hold a year, a quality tag or a language note.
        val stripped = BRACKETED.replace(input, " ")
        val deaccented = Normalizer.normalize(stripped, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
        val spaced = NON_ALNUM.replace(deaccented, " ")
        val tokens = spaced.split(' ').filter { token ->
            token.isNotBlank() &&
                token !in QUALITY_TOKENS &&
                !(token.length == 4 && token.toIntOrNull()?.let { it in 1900..2099 } == true)
        }
        return tokens.joinToString(" ")
    }

    /** Year hint from titles such as "Movie (2021)" or "Movie 2021". */
    fun extractYear(input: String): Int? {
        YEAR_IN_BRACKETS.find(input)?.let { return it.groupValues[1].toIntOrNull() }
        val m = YEAR_ANY.find(input) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    /**
     * Confidence between a provider title (plus optional year) and a TMDB candidate.
     * Mirrors the idea used by other open-source IPTV players: exact/localized/original match first,
     * then token overlap, with a year bonus/penalty.
     */
    fun score(query: String, queryYear: Int?, localizedTitle: String, originalTitle: String?, candidateYear: Int?): Double {
        val q = normalizeTitle(query)
        if (q.isBlank()) return 0.0
        var s = maxOf(
            similarity(q, normalizeTitle(localizedTitle)),
            originalTitle?.let { similarity(q, normalizeTitle(it)) } ?: 0.0
        )
        if (queryYear != null && candidateYear != null) {
            s += when (kotlin.math.abs(queryYear - candidateYear)) {
                0 -> 0.15
                1 -> 0.0
                else -> -0.35
            }
        }
        return s.coerceIn(0.0, 1.0)
    }

    private fun similarity(query: String, candidate: String): Double {
        if (query.isBlank() || candidate.isBlank()) return 0.0
        return when {
            query == candidate -> 1.0
            candidate.contains(query) || query.contains(candidate) -> 0.75
            else -> tokenOverlap(query, candidate)
        }
    }

    private fun tokenOverlap(a: String, b: String): Double {
        val left = a.split(' ').filter { it.isNotBlank() }.toSet()
        val right = b.split(' ').filter { it.isNotBlank() }.toSet()
        if (left.isEmpty() || right.isEmpty()) return 0.0
        val inter = left.intersect(right).size.toDouble()
        return inter / (left.size + right.size - inter)
    }

    /** Best candidate above [minScore], or null. Ties break on popularity. */
    fun best(results: List<TmdbSearchResult>, query: String, queryYear: Int?, minScore: Double = 0.45): TmdbSearchResult? {
        var best: TmdbSearchResult? = null
        var bestScore = 0.0
        for (r in results) {
            val s = score(query, queryYear, r.title, r.originalTitle, r.year)
            if (s > bestScore || (s == bestScore && best != null && r.popularity > best.popularity)) {
                bestScore = s
                best = r
            }
        }
        return if (best != null && bestScore >= minScore) best else null
    }
}

// ---------------------------------------------------------------------------
// Client
// ---------------------------------------------------------------------------

/**
 * Minimal TMDB v3 client.
 *
 * Credential handling:
 *  - blank credential = self-hosted proxy / key-injecting worker (like OwnTV's server tier),
 *  - a value starting with "eyJ" is treated as a v4 read access token and sent as a Bearer header,
 *  - anything else is sent as the classic `api_key` query parameter.
 */
class TmdbClient(
    baseUrl: String = DEFAULT_BASE,
    credential: String = "",
    private val language: String = "en-US"
) {
    private val base: String = baseUrl.trim().trimEnd('/').ifBlank { DEFAULT_BASE }
    private val credential: String = credential.trim()
    private val bearer: Boolean = this.credential.startsWith("eyJ")

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    private fun url(path: String, params: Map<String, String>): String {
        val sb = StringBuilder(base)
        if (!path.startsWith("/")) sb.append('/')
        sb.append(path)
        var first = true
        fun add(k: String, v: String) {
            sb.append(if (first) '?' else '&').append(k).append('=').append(encode(v))
            first = false
        }
        if (credential.isNotBlank() && !bearer) add("api_key", credential)
        if (language.isNotBlank()) add("language", language)
        for ((k, v) in params) if (v.isNotBlank()) add(k, v)
        return sb.toString()
    }

    private fun get(url: String): String? {
        val req = Request.Builder().url(url)
            .header("Accept", "application/json")
            .apply { if (bearer) header("Authorization", "Bearer $credential") }
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (e: IOException) {
            null
        } catch (e: Exception) {
            null
        }
    }

    /** One request with a fallback to TMDB's alternate hostname when the default one is unreachable. */
    private fun fetch(path: String, params: Map<String, String> = emptyMap()): String? {
        val primary = get(url(path, params))
        if (primary != null) return primary
        if (base == DEFAULT_BASE) {
            val alt = TmdbClient(SECOND_BASE, credential, language)
            return alt.get(alt.url(path, params))
        }
        return null
    }

    // -- search --------------------------------------------------------------

    fun searchMovie(query: String, year: Int? = null): List<TmdbSearchResult>? =
        parseSearch(fetch("/3/search/movie", buildMap {
            put("query", query)
            if (year != null) put("year", year.toString())
            put("include_adult", "false")
        }))

    fun searchTv(query: String, year: Int? = null): List<TmdbSearchResult>? =
        parseSearch(fetch("/3/search/tv", buildMap {
            put("query", query)
            if (year != null) put("first_air_date_year", year.toString())
            put("include_adult", "false")
        }))

    private fun parseSearch(body: String?): List<TmdbSearchResult>? {
        if (body == null) return null
        val arr = try {
            JSONObject(body).optJSONArray("results")
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val out = ArrayList<TmdbSearchResult>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("id", 0)
            if (id == 0) continue
            val date = o.optString("release_date").ifBlank { o.optString("first_air_date") }
            out.add(
                TmdbSearchResult(
                    id = id,
                    title = o.optString("title").ifBlank { o.optString("name") },
                    originalTitle = o.optString("original_title").ifBlank { o.optString("original_name") },
                    year = date.take(4).toIntOrNull(),
                    popularity = o.optDouble("popularity", 0.0),
                    posterPath = o.optString("poster_path").takeIf { it.isNotBlank() && it != "null" },
                    overview = o.optString("overview")
                )
            )
        }
        return out
    }

    // -- details -------------------------------------------------------------

    fun movieDetails(id: Int): TmdbMeta? = parseDetails(fetch("/3/movie/$id", detailParams()), isMovie = true)
    fun tvDetails(id: Int): TmdbMeta? = parseDetails(fetch("/3/tv/$id", detailParams()), isMovie = false)

    private fun detailParams(): Map<String, String> {
        val lang = language.substringBefore('-').lowercase(Locale.ROOT).takeIf { it.isNotBlank() && it != "en" }
        val mediaLangs = if (lang != null) "$lang,en,null" else "en,null"
        return mapOf(
            "append_to_response" to "credits,videos,images,external_ids",
            "include_image_language" to mediaLangs,
            "include_video_language" to mediaLangs
        )
    }

    fun parseDetails(body: String?, isMovie: Boolean): TmdbMeta? {
        if (body == null) return null
        return try {
            val o = JSONObject(body)
            val id = o.optInt("id", 0)
            if (id == 0) return null

            val title = o.optString("title").ifBlank { o.optString("name") }
            val date = o.optString("release_date").ifBlank { o.optString("first_air_date") }

            val genres = o.optJSONArray("genres")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
            } ?: emptyList()

            val credits = o.optJSONObject("credits")
            val cast = credits?.optJSONArray("cast")?.let { arr ->
                val limit = minOf(arr.length(), CAST_LIMIT)
                (0 until limit).mapNotNull { arr.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
            } ?: emptyList()
            val director = credits?.optJSONArray("crew")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.firstOrNull { it.optString("job") == "Director" }?.optString("name")
            } ?: ""

            val runtime: Int? = if (isMovie) {
                o.optInt("runtime", 0).takeIf { it > 0 }
            } else {
                o.optJSONArray("episode_run_time")?.let { arr -> if (arr.length() > 0) arr.optInt(0, 0).takeIf { it > 0 } else null }
                    ?: o.optJSONObject("last_episode_to_air")?.optInt("runtime", 0)?.takeIf { it > 0 }
            }

            val imdb = o.optJSONObject("external_ids")?.optString("imdb_id")?.takeIf { it.isNotBlank() && it != "null" }
                ?: o.optString("imdb_id").takeIf { it.isNotBlank() && it != "null" }

            var country = ""
            val prodCountries = o.optJSONArray("production_countries")
            if (prodCountries != null && prodCountries.length() > 0) {
                country = prodCountries.optJSONObject(0)?.optString("name") ?: ""
            }
            if (country.isBlank()) {
                country = when (val oc = o.opt("origin_country")) {
                    is JSONArray -> if (oc.length() > 0) oc.optString(0) else ""
                    is String -> oc.takeIf { it.isNotBlank() && it != "null" } ?: ""
                    else -> ""
                }
            }

            TmdbMeta(
                tmdbId = id,
                title = title,
                year = date.take(4).toIntOrNull(),
                overview = o.optString("overview"),
                genres = genres,
                cast = cast,
                director = director,
                runtime = runtime,
                rating = o.optDouble("vote_average", 0.0),
                votes = o.optInt("vote_count", 0),
                posterPath = o.optString("poster_path").takeIf { it.isNotBlank() && it != "null" },
                backdropPath = o.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" },
                trailerKey = parseTrailerKey(o),
                imdbId = imdb,
                tagline = o.optString("tagline"),
                country = country
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Best YouTube trailer key: official Trailer > Trailer > Teaser. */
    private fun parseTrailerKey(details: JSONObject): String? {
        val arr = details.optJSONObject("videos")?.optJSONArray("results") ?: return null
        var bestKey: String? = null
        var bestRank = Int.MAX_VALUE
        for (i in 0 until arr.length()) {
            val v = arr.optJSONObject(i) ?: continue
            if (!v.optString("site").equals("YouTube", ignoreCase = true)) continue
            val key = v.optString("key").takeIf { it.isNotBlank() } ?: continue
            val type = v.optString("type")
            val rank = when {
                type == "Trailer" && v.optBoolean("official") -> 0
                type == "Trailer" -> 1
                type == "Teaser" -> 2
                else -> continue
            }
            if (rank < bestRank) {
                bestRank = rank
                bestKey = key
            }
        }
        return bestKey
    }

    /** Quick credential/base URL check: returns the number of results for a fixed query, or null. */
    fun ping(): Int? {
        val body = fetch("/3/search/movie", mapOf("query" to "matrix", "include_adult" to "false"))
            ?: return null
        return try {
            JSONObject(body).optJSONArray("results")?.length() ?: 0
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        const val DEFAULT_BASE = "https://api.themoviedb.org"
        const val SECOND_BASE = "https://api.tmdb.org"
        private const val CAST_LIMIT = 12
    }
}
