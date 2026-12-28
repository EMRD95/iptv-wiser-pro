package dev.openstream.tv.data.api

import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------------------
// Small JSON helpers
// ---------------------------------------------------------------------------

private fun JSONObject.str(name: String, def: String = ""): String {
    if (!has(name) || isNull(name)) return def
    val v = opt(name) ?: return def
    return v.toString().let { if (it == "null") def else it }
}

private fun JSONObject.long(name: String, def: Long = 0L): Long {
    if (!has(name) || isNull(name)) return def
    return when (val v = opt(name)) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: def
        else -> def
    }
}

fun decodeMaybeBase64(input: String): String {
    val s = input.trim()
    if (s.isEmpty()) return ""
    if (s.startsWith("{") || s.startsWith("[")) return s
    val looksB64 = s.length >= 4 && s.length % 4 == 0 && s.matches(Regex("[A-Za-z0-9+/=\\s]+"))
    if (!looksB64) return s
    return try {
        String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
    } catch (_: Exception) {
        s
    }
}

// ---------------------------------------------------------------------------
// Models
// ---------------------------------------------------------------------------

data class AccountInfo(
    val status: String = "",
    val expDate: Long = 0L,
    val isTrial: Boolean = false,
    val activeCons: String = "",
    val maxConnections: String = "",
    val allowedFormats: String = "m3u8,ts",
    val username: String = "",
    val password: String = "",
    val serverUrl: String = "",
    val timezone: String = "",
    val userAgent: String = ""
)

data class XtCategory(val id: String, val name: String)

data class XtLiveStream(
    val streamId: String,
    val name: String,
    val icon: String,
    val epgChannelId: String,
    val categoryId: String,
    val num: Int,
    val tvArchive: Boolean,
    val tvArchiveDuration: Int,
    val added: String,
    val isAdult: Boolean
)

data class XtMovieStream(
    val streamId: String,
    val name: String,
    val icon: String,
    val categoryId: String,
    val containerExtension: String,
    val rating: String,
    val added: String,
    val tmdbId: String,
    val num: Int,
    val isAdult: Boolean
)

data class XtSeriesStream(
    val seriesId: String,
    val name: String,
    val cover: String,
    val categoryId: String,
    val plot: String,
    val cast: String,
    val director: String,
    val genre: String,
    val releaseDate: String,
    val lastModified: String,
    val rating: String,
    val backdrop: String,
    val youtubeTrailer: String,
    val episodeRunTime: String,
    val tmdbId: String,
    val num: Int,
    val isAdult: Boolean
)

data class XtEpisode(
    val season: Int,
    val episode: Int,
    val episodeId: String,
    val title: String,
    val containerExtension: String,
    val durationSecs: Int,
    val plot: String,
    val icon: String,
    val rating: String
)

data class XtSeason(val season: Int, val name: String, val episodeCount: Int)

data class XtSeriesInfo(
    val seasons: List<XtSeason>,
    val episodes: List<XtEpisode>,
    val plot: String = "",
    val cast: String = "",
    val director: String = "",
    val genre: String = "",
    val releaseDate: String = "",
    val rating: String = "",
    val episodeRunTime: String = "",
    val backdrop: String = "",
    val cover: String = ""
)

data class XtVodInfo(
    val plot: String = "",
    val cast: String = "",
    val director: String = "",
    val genre: String = "",
    val releaseDate: String = "",
    val duration: String = "",
    val rating: String = "",
    val backdrop: String = "",
    val trailer: String = "",
    val containerExtension: String = ""
)

data class XtProgram(
    val title: String,
    val desc: String,
    val startUtc: Long,
    val endUtc: Long,
    val channelId: String = ""
)

class XtreamException(message: String, val httpCode: Int = 0) : IOException(message)

// ---------------------------------------------------------------------------
// Client
// ---------------------------------------------------------------------------

class XtreamClient(
    baseUrl: String,
    username: String = "",
    password: String = "",
    userAgent: String = DEFAULT_USER_AGENT,
    private val cacheDir: File? = null
) {
    private val rawInputUrl: String = baseUrl.trim()
    private val username: String = username.trim()
    private val password: String = password.trim()
    private var resolvedBaseUrl: String = normalizeBase(baseUrl)
    val baseUrl: String get() = resolvedBaseUrl

    private val customUa: Boolean = userAgent.isNotBlank() && userAgent.trim() != DEFAULT_USER_AGENT
    @Volatile private var activeUa: String = userAgent.trim().ifBlank { DEFAULT_USER_AGENT }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    // Dedicated client for streaming multi-tens-of-MB catalog responses straight to disk.
    private val streamHttp: OkHttpClient by lazy {
        http.newBuilder()
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS)
            .build()
    }

    private fun stripBom(s: String): String =
        s.trimStart('\uFEFF', ' ', '\t', '\r', '\n')

    private fun extractBaseFromFinalUrl(finalUrl: String): String? {
        val cleaned = normalizeBase(finalUrl)
        return cleaned.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun uaCandidates(): List<String> {
        if (customUa) return listOf(activeUa)
        return (listOf(activeUa) + FALLBACK_USER_AGENTS).distinct()
    }

    private fun buildApiUrl(base: String, action: String, extra: Map<String, String> = emptyMap()): String {
        val sb = StringBuilder(base.trimEnd('/'))
        sb.append("/player_api.php?username=").append(enc(username))
            .append("&password=").append(enc(password))
        if (action.isNotEmpty()) sb.append("&action=").append(enc(action))
        for ((k, v) in extra) sb.append("&").append(enc(k)).append("=").append(enc(v))
        return sb.toString()
    }

    private fun executeSingle(
        url: String,
        ua: String,
        timeoutSec: Long? = null,
        includeFormContentType: Boolean = false
    ): Pair<String, String> {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "application/json, text/plain, */*")
        if (includeFormContentType) {
            builder.header("Content-Type", "application/x-www-form-urlencoded")
        }
        val client = if (timeoutSec != null) {
            http.newBuilder()
                .readTimeout(timeoutSec, TimeUnit.SECONDS)
                .callTimeout(timeoutSec + 30, TimeUnit.SECONDS)
                .build()
        } else http
        try {
            client.newCall(builder.build()).execute().use { resp ->
                val body = stripBom(resp.body?.string() ?: "")
                if (!resp.isSuccessful) {
                    throw XtreamException("HTTP ${resp.code}", resp.code)
                }
                return body to resp.request.url.toString()
            }
        } catch (e: XtreamException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw XtreamException(e.message ?: "Unknown error")
        }
    }

    private fun request(url: String, timeoutSec: Long? = null): String {
        var lastError: Exception? = null
        for (ua in uaCandidates()) {
            try {
                val (body, _) = executeSingle(url, ua, timeoutSec, includeFormContentType = false)
                activeUa = ua
                return body
            } catch (e: XtreamException) {
                lastError = e
                if (e.httpCode != 403 && e.httpCode != 404 && e.httpCode != 406) throw e
            }
        }
        throw lastError ?: XtreamException("Request failed")
    }

    private fun api(action: String, extra: Map<String, String> = emptyMap()): String {
        return request(buildApiUrl(resolvedBaseUrl, action, extra))
    }

    /**
     * Streams a large API response straight to a temporary file (constant ~64 KiB RAM buffer)
     * so huge 300k-item catalogs never allocate multi-hundred-MB Strings or JSONArrays in heap.
     */
    fun downloadActionToFile(
        action: String,
        extra: Map<String, String> = emptyMap(),
        onBytes: ((Long) -> Unit)? = null
    ): File {
        val url = buildApiUrl(resolvedBaseUrl, action, extra)
        var lastError: Exception? = null
        for (ua in uaCandidates()) {
            val tmp = File.createTempFile("xtream_${action}_", ".json", cacheDir?.apply { mkdirs() })
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", ua)
                    .header("Accept", "application/json, text/plain, */*")
                    .build()
                streamHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw XtreamException("HTTP ${resp.code}", resp.code)
                    }
                    val body = resp.body ?: throw XtreamException("Empty server response")
                    BufferedInputStream(body.byteStream(), 131_072).use { input ->
                        BufferedOutputStream(FileOutputStream(tmp), 131_072).use { output ->
                            val buf = ByteArray(131_072)
                            var total = 0L
                            var lastReport = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                total += read
                                if (onBytes != null && total - lastReport >= 524_288L) {
                                    lastReport = total
                                    onBytes(total)
                                }
                            }
                            onBytes?.invoke(total)
                        }
                    }
                }
                activeUa = ua
                return tmp
            } catch (e: XtreamException) {
                tmp.delete()
                lastError = e
                if (e.httpCode != 403 && e.httpCode != 404 && e.httpCode != 406) throw e
            } catch (e: IOException) {
                tmp.delete()
                throw e
            } catch (e: Exception) {
                tmp.delete()
                throw XtreamException(e.message ?: "Unknown error")
            }
        }
        throw lastError ?: XtreamException("Request failed")
    }

    private fun enc(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // -- Auth ---------------------------------------------------------------

    private fun baseCandidatesForLogin(): List<String> {
        val out = LinkedHashSet<String>()
        if (resolvedBaseUrl.isNotEmpty()) out.add(resolvedBaseUrl)
        // If user omitted scheme or used plain HTTP without a custom port, also try HTTPS on 404/failure.
        val parsed = resolvedBaseUrl.toHttpUrlOrNull()
        if (parsed != null && parsed.scheme == "http") {
            val isDefaultHttpPort = parsed.port == 80
            val explicitHttp = rawInputUrl.lowercase(Locale.ROOT).startsWith("http://")
            if (isDefaultHttpPort || !explicitHttp) {
                val httpsBase = parsed.newBuilder()
                    .scheme("https")
                    .port(if (isDefaultHttpPort) 443 else parsed.port)
                    .build()
                    .toString()
                    .trimEnd('/')
                out.add(httpsBase)
            }
        }
        return out.toList()
    }

    fun login(): AccountInfo {
        if (resolvedBaseUrl.isEmpty()) throw XtreamException("Invalid server URL")
        var lastError: Exception? = null
        val bases = baseCandidatesForLogin()
        val uas = uaCandidates()

        for (candidateBase in bases) {
            for (ua in uas) {
                try {
                    val reqUrl = buildApiUrl(candidateBase, "")
                    val (raw, finalUrl) = executeSingle(reqUrl, ua, includeFormContentType = true)
                    val info = parseLoginResponse(raw, candidateBase, finalUrl, ua)
                    resolvedBaseUrl = info.serverUrl.ifBlank { candidateBase }
                    activeUa = ua
                    return info
                } catch (e: XtreamException) {
                    lastError = e
                    // Explicit auth refusal (wrong credentials / expired) — stop immediately.
                    if (e.httpCode == 0 && e.message != "Invalid server response") throw e
                    if (e.httpCode == 401) throw e
                    // On 403/404/406 or non-JSON HTML redirect page, try next UA or HTTPS candidate.
                    if (e.httpCode != 0 && e.httpCode != 403 && e.httpCode != 404 && e.httpCode != 406) {
                        throw e
                    }
                } catch (e: IOException) {
                    lastError = e
                    // Network error on HTTP candidate: break inner UA loop and try HTTPS candidate if available.
                    break
                }
            }
        }
        throw lastError ?: XtreamException("Invalid server response")
    }

    private fun parseLoginResponse(
        raw: String,
        candidateBase: String,
        finalUrl: String,
        usedUa: String
    ): AccountInfo {
        val json = try {
            JSONObject(stripBom(raw))
        } catch (e: Exception) {
            throw XtreamException("Invalid server response")
        }
        val user = json.optJSONObject("user_info") ?: throw XtreamException("Invalid server response")
        val server = json.optJSONObject("server_info")
        val hasAuthField = user.has("auth") && !user.isNull("auth")
        val auth = if (hasAuthField) {
            val v = user.opt("auth")
            when (v) {
                is Number -> if (v.toInt() == 1) 1 else 0
                is Boolean -> if (v) 1 else 0
                else -> if (v?.toString() == "1" || v?.toString().equals("true", true)) 1 else 0
            }
        } else {
            // Some custom panels omit `auth` when status is Active/Trial.
            val st = user.str("status").lowercase(Locale.ROOT)
            if (st == "active" || st == "trial") 1 else 0
        }
        if (auth != 1) {
            val msg = user.str("message")
            throw XtreamException(if (msg.isNotBlank()) msg else "auth_failed")
        }
        val exp = user.str("exp_date").toLongOrNull()
        val formats = user.optJSONArray("allowed_output_formats")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.joinToString(",")
        }?.ifBlank { "m3u8,ts" } ?: "m3u8,ts"
        // Capture redirected base URL when the panel redirected player_api.php to another host/scheme/path.
        val resolved = if (finalUrl.contains("/player_api.php", ignoreCase = true)) {
            extractBaseFromFinalUrl(finalUrl) ?: candidateBase
        } else {
            candidateBase
        }
        return AccountInfo(
            status = user.str("status"),
            expDate = exp ?: 0L,
            isTrial = user.str("is_trial") == "1",
            activeCons = user.str("active_cons"),
            maxConnections = user.str("max_connections"),
            allowedFormats = formats,
            // Always preserve caller-provided credentials so masked server responses never break later calls.
            username = username,
            password = password,
            serverUrl = resolved,
            timezone = server?.str("timezone") ?: "",
            userAgent = usedUa
        )
    }

    // -- Categories ---------------------------------------------------------

    fun liveCategories(): List<XtCategory> = parseCategories(api("get_live_categories"))
    fun vodCategories(): List<XtCategory> = parseCategories(api("get_vod_categories"))
    fun seriesCategories(): List<XtCategory> = parseCategories(api("get_series_categories"))

    private fun parseCategories(raw: String): List<XtCategory> {
        val arr = try {
            JSONArray(raw)
        } catch (e: Exception) {
            return emptyList()
        }
        val out = ArrayList<XtCategory>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.str("category_id")
            if (id.isEmpty()) continue
            out.add(XtCategory(id, o.str("category_name", "Category $id")))
        }
        return out
    }

    // -- Streams (streaming JsonReader to avoid OOM on huge catalogs) ------

    fun liveStreams(): List<XtLiveStream> = readAllFromTemp("get_live_streams") { reader, out ->
        while (true) {
            val batch = readLiveBatch(reader, STREAM_BATCH_SIZE)
            if (batch.isEmpty()) break
            out.addAll(batch)
        }
    }

    fun liveStreamsByCategory(categoryId: String): List<XtLiveStream> =
        readAllFromTemp("get_live_streams", mapOf("category_id" to categoryId)) { reader, out ->
            while (true) {
                val batch = readLiveBatch(reader, STREAM_BATCH_SIZE)
                if (batch.isEmpty()) break
                out.addAll(batch)
            }
        }

    fun movies(): List<XtMovieStream> = readAllFromTemp("get_vod_streams") { reader, out ->
        while (true) {
            val batch = readMovieBatch(reader, STREAM_BATCH_SIZE)
            if (batch.isEmpty()) break
            out.addAll(batch)
        }
    }

    fun moviesByCategory(categoryId: String): List<XtMovieStream> =
        readAllFromTemp("get_vod_streams", mapOf("category_id" to categoryId)) { reader, out ->
            while (true) {
                val batch = readMovieBatch(reader, STREAM_BATCH_SIZE)
                if (batch.isEmpty()) break
                out.addAll(batch)
            }
        }

    fun series(): List<XtSeriesStream> = readAllFromTemp("get_series") { reader, out ->
        while (true) {
            val batch = readSeriesBatch(reader, STREAM_BATCH_SIZE)
            if (batch.isEmpty()) break
            out.addAll(batch)
        }
    }

    fun seriesByCategory(categoryId: String): List<XtSeriesStream> =
        readAllFromTemp("get_series", mapOf("category_id" to categoryId)) { reader, out ->
            while (true) {
                val batch = readSeriesBatch(reader, STREAM_BATCH_SIZE)
                if (batch.isEmpty()) break
                out.addAll(batch)
            }
        }

    private fun <T> readAllFromTemp(
        action: String,
        extra: Map<String, String> = emptyMap(),
        consume: (JsonReader, MutableList<T>) -> Unit
    ): List<T> {
        val file = downloadActionToFile(action, extra)
        return try {
            val reader = openJsonArrayReader(file) ?: return emptyList()
            val out = ArrayList<T>()
            reader.use { consume(it, out) }
            out
        } finally {
            file.delete()
        }
    }

    private fun parseBackdrop(o: JSONObject): String {
        val b = o.opt("backdrop_path")
        return when (b) {
            is JSONArray -> (0 until b.length()).mapNotNull { b.optString(it).takeIf { s -> s.isNotBlank() } }.firstOrNull() ?: ""
            is String -> b
            else -> ""
        }
    }

    // -- Details ------------------------------------------------------------

    fun seriesInfo(seriesId: String): XtSeriesInfo {
        val raw = api("get_series_info", mapOf("series_id" to seriesId))
        val json = try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw XtreamException("Invalid series response")
        }
        val episodes = ArrayList<XtEpisode>()
        val epNode = json.opt("episodes")
        val seasons = ArrayList<XtSeason>()
        if (epNode is JSONObject) {
            val keys = epNode.keys()
            while (keys.hasNext()) {
                val seasonKey = keys.next()
                val seasonNum = seasonKey.toIntOrNull() ?: 1
                val list = epNode.optJSONArray(seasonKey) ?: continue
                for (i in 0 until list.length()) {
                    val e = list.optJSONObject(i) ?: continue
                    val info = e.optJSONObject("info") ?: JSONObject()
                    val duration = info.str("duration_secs").toIntOrNull()
                        ?: parseDurationToSecs(info.str("duration"))
                    episodes.add(
                        XtEpisode(
                            season = seasonNum,
                            episode = e.str("episode_num").toIntOrNull() ?: (i + 1),
                            episodeId = e.str("id"),
                            title = e.str("title"),
                            containerExtension = e.str("container_extension", "mp4").ifBlank { "mp4" },
                            durationSecs = duration,
                            plot = info.str("plot"),
                            icon = e.str("movie_image").ifBlank { info.str("movie_image") },
                            rating = info.str("rating")
                        )
                    )
                }
            }
        } else if (epNode is JSONArray) {
            for (i in 0 until epNode.length()) {
                val e = epNode.optJSONObject(i) ?: continue
                val info = e.optJSONObject("info") ?: JSONObject()
                episodes.add(
                    XtEpisode(
                        season = e.str("season").toIntOrNull() ?: 1,
                        episode = e.str("episode_num").toIntOrNull() ?: (i + 1),
                        episodeId = e.str("id"),
                        title = e.str("title"),
                        containerExtension = e.str("container_extension", "mp4").ifBlank { "mp4" },
                        durationSecs = info.str("duration_secs").toIntOrNull() ?: 0,
                        plot = info.str("plot"),
                        icon = e.str("movie_image"),
                        rating = info.str("rating")
                    )
                )
            }
        }
        val seasonsArr = json.optJSONArray("seasons")
        if (seasonsArr != null) {
            for (i in 0 until seasonsArr.length()) {
                val s = seasonsArr.optJSONObject(i) ?: continue
                val n = s.str("season_number").toIntOrNull() ?: (i + 1)
                seasons.add(XtSeason(n, s.str("name", "Season $n"), s.str("episode_count").toIntOrNull() ?: 0))
            }
        }
        if (seasons.isEmpty()) {
            episodes.map { it.season }.distinct().sorted().forEach { s ->
                seasons.add(XtSeason(s, "Season $s", episodes.count { it.season == s }))
            }
        }
        val info = json.optJSONObject("info") ?: JSONObject()
        return XtSeriesInfo(
            seasons = seasons.sortedBy { it.season },
            episodes = episodes.sortedWith(compareBy({ it.season }, { it.episode })),
            plot = info.str("plot"),
            cast = info.str("cast"),
            director = info.str("director"),
            genre = info.str("genre"),
            releaseDate = info.str("releaseDate"),
            rating = info.str("rating"),
            episodeRunTime = info.str("episode_run_time"),
            backdrop = parseBackdrop(info),
            cover = info.str("cover")
        )
    }

    fun vodInfo(vodId: String): XtVodInfo {
        val raw = api("get_vod_info", mapOf("vod_id" to vodId))
        val json = try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw XtreamException("Invalid VOD response")
        }
        val info = json.optJSONObject("info") ?: JSONObject()
        val movieData = json.optJSONObject("movie_data") ?: JSONObject()
        return XtVodInfo(
            plot = info.str("plot").ifBlank { info.str("description") },
            cast = info.str("cast"),
            director = info.str("director"),
            genre = info.str("genre"),
            releaseDate = info.str("releasedate").ifBlank { info.str("release_date") },
            duration = info.str("duration"),
            rating = info.str("rating"),
            backdrop = parseBackdrop(info).ifBlank { parseBackdrop(movieData) },
            trailer = info.str("youtube_trailer").ifBlank { info.str("trailer") },
            containerExtension = movieData.str("container_extension")
        )
    }

    // -- EPG ----------------------------------------------------------------

    fun shortEpg(streamId: String, limit: Int = 8): List<XtProgram> {
        val raw = api("get_short_epg", mapOf("stream_id" to streamId, "limit" to limit.toString()))
        return parseEpgListings(raw)
    }

    fun simpleDataTable(streamId: String): List<XtProgram> {
        val raw = api("get_simple_data_table", mapOf("stream_id" to streamId))
        return parseEpgListings(raw)
    }

    private fun parseEpgListings(raw: String): List<XtProgram> {
        val json = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return emptyList()
        }
        val arr = json.optJSONArray("epg_listings") ?: return emptyList()
        val out = ArrayList<XtProgram>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = decodeMaybeBase64(o.str("title")).ifBlank { o.str("title") }
            val desc = decodeMaybeBase64(o.str("description"))
            val startTs = o.str("start_timestamp").toLongOrNull()
            val stopTs = o.str("stop_timestamp").toLongOrNull()
            val startUtc: Long
            val endUtc: Long
            if (startTs != null && startTs > 0) {
                startUtc = startTs * 1000L
                endUtc = (stopTs ?: (startTs + 3600)) * 1000L
            } else {
                val s = parseServerDate(o.str("start"))
                val e = parseServerDate(o.str("stop"))
                startUtc = s
                endUtc = if (e > s) e else s + 3600_000L
            }
            out.add(XtProgram(title, desc, startUtc, endUtc, o.str("channel_id")))
        }
        return out.sortedBy { it.startUtc }
    }

    private fun parseServerDate(value: String): Long {
        if (value.isBlank()) return 0L
        val patterns = arrayOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd")
        for (p in patterns) {
            try {
                val sdf = SimpleDateFormat(p, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val d = sdf.parse(value.trim())
                if (d != null) return d.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    fun epgXmlUrl(): String = "$baseUrl/xmltv.php?username=${enc(username)}&password=${enc(password)}"

    // -- Stream URLs --------------------------------------------------------

    private fun liveExtension(): String =
        if (allowedFormats.split(",").any { it.trim().equals("m3u8", true) }) "m3u8" else "ts"

    private var allowedFormats: String = "m3u8,ts"

    fun withAllowedFormats(formats: String): XtreamClient {
        allowedFormats = formats.ifBlank { "m3u8,ts" }
        return this
    }

    fun liveUrl(streamId: String, ext: String? = null): String =
        "$baseUrl/live/${encPath(username)}/${encPath(password)}/$streamId.${ext ?: liveExtension()}"

    fun movieUrl(streamId: String, containerExtension: String): String =
        "$baseUrl/movie/${encPath(username)}/${encPath(password)}/$streamId.${containerExtension.ifBlank { "mp4" }}"

    fun seriesUrl(episodeId: String, containerExtension: String): String =
        "$baseUrl/series/${encPath(username)}/${encPath(password)}/$episodeId.${containerExtension.ifBlank { "mp4" }}"

    fun timeshiftUrl(streamId: String, startUtcMs: Long, durationMinutes: Int, timezone: String): String {
        val tz = try {
            TimeZone.getTimeZone(timezone.ifBlank { "UTC" })
        } catch (e: Exception) {
            TimeZone.getTimeZone("UTC")
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US)
        sdf.timeZone = tz
        val start = sdf.format(java.util.Date(startUtcMs))
        val dur = durationMinutes.coerceAtLeast(1)
        return "$baseUrl/timeshift/${encPath(username)}/${encPath(password)}/$dur/$start/$streamId.${liveExtension()}"
    }

    private fun encPath(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        // Default OkHttp UA matches what original Smarters Pro sends and avoids WAF 403/404 blocks.
        const val DEFAULT_USER_AGENT = "okhttp/4.12.0"
        const val STREAM_BATCH_SIZE = 500

        /**
         * Returns true iff [file] begins with a JSON array token `[` after any optional UTF-8 BOM
         * and whitespace, without loading the file into memory.
         */
        fun isJsonArrayFile(file: File): Boolean {
            if (!file.exists() || file.length() == 0L) return false
            return try {
                BufferedInputStream(FileInputStream(file), 4096).use { input ->
                    val b = ByteArray(3)
                    input.mark(3)
                    val n = input.read(b)
                    val hasBom = n == 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()
                    if (!hasBom) input.reset()
                    while (true) {
                        val c = input.read()
                        if (c < 0) return false
                        if (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code) continue
                        return c == '['.code
                    }
                    @Suppress("UNREACHABLE_CODE") false
                }
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Opens a lenient UTF-8 [JsonReader] positioned just inside the top-level JSON array,
         * or returns null if the file is empty or does not contain a JSON array.
         */
        fun openJsonArrayReader(file: File): JsonReader? {
            if (!isJsonArrayFile(file)) return null
            val input = BufferedInputStream(FileInputStream(file), 65_536)
            return try {
                val b = ByteArray(3)
                input.mark(3)
                val n = input.read(b)
                val hasBom = n == 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()
                if (!hasBom) input.reset()
                val reader = JsonReader(InputStreamReader(input, StandardCharsets.UTF_8))
                reader.isLenient = true
                if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                    reader.close()
                    return null
                }
                reader.beginArray()
                reader
            } catch (_: Exception) {
                runCatching { input.close() }
                null
            }
        }

        private fun JsonReader.readScalar(): String = when (peek()) {
            JsonToken.NULL -> { nextNull(); "" }
            JsonToken.STRING, JsonToken.NUMBER -> nextString().let { if (it == "null") "" else it }
            JsonToken.BOOLEAN -> if (nextBoolean()) "1" else "0"
            else -> { skipValue(); "" }
        }

        private fun JsonReader.readBackdrop(): String = when (peek()) {
            JsonToken.STRING -> nextString().let { if (it == "null") "" else it }
            JsonToken.BEGIN_ARRAY -> {
                var first = ""
                beginArray()
                while (hasNext()) {
                    val v = readScalar()
                    if (first.isEmpty() && v.isNotBlank()) first = v
                }
                endArray()
                first
            }
            else -> { skipValue(); "" }
        }

        fun readLiveBatch(reader: JsonReader, batchSize: Int = STREAM_BATCH_SIZE): List<XtLiveStream> {
            val out = ArrayList<XtLiveStream>(batchSize)
            while (out.size < batchSize && reader.hasNext()) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    reader.skipValue()
                    continue
                }
                reader.beginObject()
                var id = ""
                var name = ""
                var icon = ""
                var epgChannelId = ""
                var categoryId = ""
                var num = 0
                var tvArchive = false
                var tvArchiveDuration = 0
                var added = ""
                var isAdult = false
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "stream_id" -> id = reader.readScalar()
                        "name" -> name = reader.readScalar()
                        "stream_icon" -> icon = reader.readScalar()
                        "epg_channel_id" -> epgChannelId = reader.readScalar()
                        "category_id" -> categoryId = reader.readScalar()
                        "num" -> num = reader.readScalar().toIntOrNull() ?: 0
                        "tv_archive" -> tvArchive = reader.readScalar() == "1"
                        "tv_archive_duration" -> tvArchiveDuration = reader.readScalar().toIntOrNull() ?: 0
                        "added" -> added = reader.readScalar()
                        "is_adult" -> isAdult = reader.readScalar() == "1"
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                if (id.isNotEmpty()) {
                    out.add(
                        XtLiveStream(
                            streamId = id,
                            name = name.ifEmpty { "Channel $id" },
                            icon = icon,
                            epgChannelId = epgChannelId,
                            categoryId = categoryId,
                            num = num,
                            tvArchive = tvArchive,
                            tvArchiveDuration = tvArchiveDuration,
                            added = added,
                            isAdult = isAdult
                        )
                    )
                }
            }
            return out
        }

        fun readMovieBatch(reader: JsonReader, batchSize: Int = STREAM_BATCH_SIZE): List<XtMovieStream> {
            val out = ArrayList<XtMovieStream>(batchSize)
            while (out.size < batchSize && reader.hasNext()) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    reader.skipValue()
                    continue
                }
                reader.beginObject()
                var id = ""
                var name = ""
                var icon = ""
                var categoryId = ""
                var ext = "mp4"
                var rating = ""
                var added = ""
                var tmdbId = ""
                var num = 0
                var isAdult = false
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "stream_id" -> id = reader.readScalar()
                        "name" -> name = reader.readScalar()
                        "stream_icon" -> icon = reader.readScalar()
                        "category_id" -> categoryId = reader.readScalar()
                        "container_extension" -> {
                            val v = reader.readScalar()
                            if (v.isNotBlank()) ext = v
                        }
                        "rating" -> rating = reader.readScalar()
                        "added" -> added = reader.readScalar()
                        "tmdb_id" -> tmdbId = reader.readScalar()
                        "num" -> num = reader.readScalar().toIntOrNull() ?: 0
                        "is_adult" -> isAdult = reader.readScalar() == "1"
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                if (id.isNotEmpty()) {
                    out.add(
                        XtMovieStream(
                            streamId = id,
                            name = name.ifEmpty { "Movie $id" }.trim(),
                            icon = icon,
                            categoryId = categoryId,
                            containerExtension = ext,
                            rating = rating,
                            added = added,
                            tmdbId = tmdbId,
                            num = num,
                            isAdult = isAdult
                        )
                    )
                }
            }
            return out
        }

        fun readSeriesBatch(reader: JsonReader, batchSize: Int = STREAM_BATCH_SIZE): List<XtSeriesStream> {
            val out = ArrayList<XtSeriesStream>(batchSize)
            while (out.size < batchSize && reader.hasNext()) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    reader.skipValue()
                    continue
                }
                reader.beginObject()
                var id = ""
                var name = ""
                var cover = ""
                var categoryId = ""
                var plot = ""
                var cast = ""
                var director = ""
                var genre = ""
                var releaseDate = ""
                var lastModified = ""
                var rating = ""
                var backdrop = ""
                var youtubeTrailer = ""
                var episodeRunTime = ""
                var tmdbId = ""
                var num = 0
                var isAdult = false
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "series_id" -> id = reader.readScalar()
                        "name" -> name = reader.readScalar()
                        "cover" -> cover = reader.readScalar()
                        "category_id" -> categoryId = reader.readScalar()
                        "plot" -> plot = reader.readScalar()
                        "cast" -> cast = reader.readScalar()
                        "director" -> director = reader.readScalar()
                        "genre" -> genre = reader.readScalar()
                        "releaseDate" -> releaseDate = reader.readScalar()
                        "last_modified" -> lastModified = reader.readScalar()
                        "rating" -> rating = reader.readScalar()
                        "backdrop_path" -> backdrop = reader.readBackdrop()
                        "youtube_trailer" -> youtubeTrailer = reader.readScalar()
                        "episode_run_time" -> episodeRunTime = reader.readScalar()
                        "tmdb_id" -> tmdbId = reader.readScalar()
                        "num" -> num = reader.readScalar().toIntOrNull() ?: 0
                        "is_adult" -> isAdult = reader.readScalar() == "1"
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                if (id.isNotEmpty()) {
                    out.add(
                        XtSeriesStream(
                            seriesId = id,
                            name = name.ifEmpty { "Series $id" },
                            cover = cover,
                            categoryId = categoryId,
                            plot = plot,
                            cast = cast,
                            director = director,
                            genre = genre,
                            releaseDate = releaseDate,
                            lastModified = lastModified,
                            rating = rating,
                            backdrop = backdrop,
                            youtubeTrailer = youtubeTrailer,
                            episodeRunTime = episodeRunTime,
                            tmdbId = tmdbId,
                            num = num,
                            isAdult = isAdult
                        )
                    )
                }
            }
            return out
        }

        val FALLBACK_USER_AGENTS = listOf(
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
            "VLC/3.0.20 LibVLC/3.0.20",
            "Lavf/60.16.100"
        )

        fun normalizeBase(input: String): String {
            var s = input.replace("\uFEFF", "").replace("\u200B", "").trim()
            if (s.isEmpty()) return ""
            // Drop any stray internal whitespace/newlines from copy-paste.
            s = s.replace(Regex("\\s+"), "")
            val q = s.indexOf('?')
            if (q >= 0) s = s.substring(0, q)
            val hash = s.indexOf('#')
            if (hash >= 0) s = s.substring(0, hash)
            val lower = s.lowercase(Locale.ROOT)
            for (marker in listOf(
                "/player_api.php",
                "/panel_api.php",
                "/get.php",
                "/xmltv.php",
                "/api.php",
                "/portal.php",
                "/c/server/load.php"
            )) {
                val idx = lower.indexOf(marker)
                if (idx >= 0) {
                    s = s.substring(0, idx)
                    break
                }
            }
            if (s.lowercase(Locale.ROOT).endsWith("/c/")) s = s.dropLast(3)
            else if (s.lowercase(Locale.ROOT).endsWith("/c")) s = s.dropLast(2)
            s = s.trimEnd('/')
            val lowAfter = s.lowercase(Locale.ROOT)
            s = when {
                lowAfter.startsWith("http://") -> "http://" + s.substring(7).replace(Regex("/{2,}"), "/")
                lowAfter.startsWith("https://") -> "https://" + s.substring(8).replace(Regex("/{2,}"), "/")
                else -> "http://" + s.replace(Regex("/{2,}"), "/")
            }
            return s.trimEnd('/')
        }

        fun parseDurationToSecs(value: String): Int {
            if (value.isBlank()) return 0
            return try {
                val parts = value.split(":").map { it.trim().toIntOrNull() ?: 0 }
                when (parts.size) {
                    3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                    2 -> parts[0] * 60 + parts[1]
                    1 -> parts[0] * 60
                    else -> 0
                }
            } catch (e: Exception) {
                0
            }
        }
    }
}
