package dev.openstream.tv.data.api

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Optional MAG / Stalker device metadata persisted as compact JSON inside `ProfileEntity.password`
 * (keeps Room schema unchanged while supporting portals that check SN / Device ID / Signature).
 */
data class StalkerConfig(
    val serialNumber: String = "",
    val deviceId: String = "",
    val deviceId2: String = "",
    val signature: String = "",
    val timezone: String = "",
    val portalType: String = "", // "" | "vod" | "series"
    val stbModel: String = "MAG250",
    val login: String = "",
    val password: String = ""
) {
    fun toJson(): String {
        if (serialNumber.isBlank() && deviceId.isBlank() && deviceId2.isBlank() &&
            signature.isBlank() && timezone.isBlank() && portalType.isBlank() &&
            (stbModel.isBlank() || stbModel == "MAG250") &&
            login.isBlank() && password.isBlank()
        ) return ""
        return JSONObject().apply {
            if (serialNumber.isNotBlank()) put("sn", serialNumber.trim())
            if (deviceId.isNotBlank()) put("device_id", deviceId.trim())
            if (deviceId2.isNotBlank()) put("device_id2", deviceId2.trim())
            if (signature.isNotBlank()) put("signature", signature.trim())
            if (timezone.isNotBlank()) put("timezone", timezone.trim())
            if (portalType.isNotBlank()) put("portal_type", portalType.trim())
            if (stbModel.isNotBlank() && stbModel != "MAG250") put("stb_model", stbModel.trim())
            if (login.isNotBlank()) put("login", login.trim())
            if (password.isNotBlank()) put("password", password)
        }.toString()
    }

    companion object {
        fun fromJson(raw: String): StalkerConfig {
            val s = raw.trim()
            if (s.isEmpty() || !s.startsWith("{")) return StalkerConfig()
            return try {
                val obj = JSONObject(s)
                StalkerConfig(
                    serialNumber = obj.optString("sn", "").trim(),
                    deviceId = obj.optString("device_id", "").trim(),
                    deviceId2 = obj.optString("device_id2", "").trim(),
                    signature = obj.optString("signature", "").trim(),
                    timezone = obj.optString("timezone", "").trim(),
                    portalType = obj.optString("portal_type", "").trim(),
                    stbModel = obj.optString("stb_model", "MAG250").trim().ifBlank { "MAG250" },
                    login = obj.optString("login", "").trim(),
                    password = obj.optString("password", "")
                )
            } catch (_: Exception) {
                StalkerConfig()
            }
        }
    }
}

data class StbModelSpec(
    val model: String,
    val userAgent: String,
    val imageVersion: String,
    val hwVersion: String,
    val verDescription: String
)

data class StalkerSubtitle(
    val url: String,
    val language: String = "",
    val label: String = ""
)

data class StalkerPlayLink(
    val url: String,
    val subtitles: List<StalkerSubtitle> = emptyList()
)

data class StalkerPage<T>(
    val items: List<T>,
    val totalItems: Int,
    val maxPageItems: Int
)

data class StalkerCategory(
    val id: String,
    val name: String,
    val censored: Boolean = false
)

data class StalkerLiveStream(
    val streamId: String,
    val name: String,
    val icon: String,
    val categoryId: String,
    val num: Int,
    val cmd: String,
    val tvArchive: Boolean,
    val tvArchiveDuration: Int,
    val isAdult: Boolean
)

data class StalkerVodItem(
    val streamId: String,
    val name: String,
    val icon: String,
    val categoryId: String,
    val containerExtension: String,
    val rating: String,
    val added: String,
    val tmdbId: String,
    val num: Int,
    val cmd: String,
    val plot: String,
    val cast: String,
    val director: String,
    val genre: String,
    val releaseDate: String,
    val duration: String,
    val backdrop: String,
    val isSeries: Boolean,
    val isAdult: Boolean
)

data class StalkerEpisode(
    val season: Int,
    val episode: Int,
    val episodeId: String,
    val title: String,
    val containerExtension: String,
    val durationSecs: Int,
    val plot: String,
    val icon: String,
    val rating: String,
    val cmd: String
)

data class StalkerEpisodeDescriptor(
    val type: String, // "series" | "vod"
    val videoId: String,
    val seasonId: String,
    val episodeId: String,
    val seriesNumber: Int,
    val parentCmd: String
)

open class StalkerException(message: String, val httpCode: Int = 0) : IOException(message)

/**
 * Infomir MAG / Stalker Portal (Ministra Middleware) API client.
 *
 * Handles real-world clone quirks:
 * - Endpoint auto-discovery (`/portal.php`, `/server/load.php`, `/c/server/load.php`, `/stalker_portal/...`)
 * - MAG User-Agent fallback and `Cookie: mac=...` + `X-User-Agent` headers
 * - Thread-safe `handshake()` token acquisition and single-shot automatic token refresh on 401/403/auth error
 * - Defensive JSON parsing (`js` object vs direct array, associative `"0": {...}` objects, BOM, `false`/`null`)
 * - Safe pagination with `total_items` / `max_page_items`, duplicate-page loop detection, hard cap, and retry/backoff
 * - Live `get_all_channels` with fallback to paginated `get_ordered_list` (`genre=*` or per-genre)
 * - Series on both modern Ministra (`type=series`) and legacy Stalker 5.2 (`type=vod` with `is_series=1`, `cmd: null`, inline `series: [1,2,...]`)
 * - Ephemeral stream resolution via `create_link` with command-prefix stripping (`ffmpeg `, `ffrt `, `auto `, ...)
 */
class StalkerClient(
    portalUrl: String,
    macAddress: String,
    private val config: StalkerConfig = StalkerConfig(),
    userAgent: String = DEFAULT_USER_AGENT,
    private val retryDelayMs: Long = 350L,
    private val maxPagesHard: Int = 2500,
    private val pageDelayMs: Long = 0L
) {
    private val rawPortalInput: String = portalUrl.trim()
    val mac: String = normalizeMac(macAddress) ?: throw IllegalArgumentException("invalid_mac")

    @Volatile private var resolvedEndpoint: String = normalizePortalUrl(portalUrl)
    val endpointUrl: String get() = resolvedEndpoint

    private val modelSpec: StbModelSpec = modelSpecFor(config.stbModel)
    private val customUa: Boolean = userAgent.isNotBlank() && userAgent.trim() != DEFAULT_USER_AGENT && userAgent.trim() != modelSpec.userAgent
    @Volatile private var activeUa: String = when {
        customUa -> userAgent.trim()
        userAgent.isBlank() || userAgent.trim() == DEFAULT_USER_AGENT -> modelSpec.userAgent
        else -> userAgent.trim()
    }

    private val tokenLock = Any()
    @Volatile private var token: String = ""
    @Volatile private var handshakeRandom: String = ""
    @Volatile private var timezone: String = config.timezone.ifBlank { "UTC" }
    @Volatile private var epgInfoCache: Pair<Long, Map<String, List<XtProgram>>>? = null

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    // -----------------------------------------------------------------------
    // Authentication & low-level requests
    // -----------------------------------------------------------------------

    fun login(): AccountInfo {
        val candidates = endpointCandidates(rawPortalInput)
        if (candidates.isEmpty()) throw IllegalArgumentException("missing_fields")

        var lastError: Exception? = null
        var matched = false
        outer@ for (cand in candidates) {
            for (ua in uaCandidates()) {
                try {
                    val body = executeRaw(cand, "stb", "handshake", mapOf("token" to token, "prehash" to "0"), ua, includeAuth = false)
                    val (parsedToken, parsedRandom) = extractHandshake(body)
                    if (parsedToken.isNotBlank()) {
                        resolvedEndpoint = cand
                        activeUa = ua
                        synchronized(tokenLock) {
                            token = parsedToken
                            handshakeRandom = parsedRandom
                        }
                        matched = true
                        break@outer
                    }
                    lastError = StalkerException("Invalid Stalker portal response")
                } catch (e: StalkerException) {
                    lastError = e
                    if (e.httpCode == 401 || (e.httpCode == 0 && isAuthFailure(e.message.orEmpty()))) {
                        throw StalkerException("Invalid MAC or unauthorized", e.httpCode)
                    }
                    // 404 means wrong endpoint path; try next candidate immediately.
                    if (e.httpCode == 404) break
                } catch (e: IOException) {
                    lastError = e
                    // Network unreachable/timeout on this host won't be solved by trying other UAs.
                    break
                }
            }
        }
        if (!matched) {
            throw lastError ?: StalkerException("Invalid Stalker portal response")
        }

        var profileObj = runCatching { fetchProfileObject() }.getOrNull()

        // Hybrid Stalker portals (status=2 / "Authentication request") require `do_auth` with login + password.
        if (profileObj != null && profileObj.str("status") == "2") {
            if (config.login.isBlank()) {
                throw StalkerException("Portal requires login and password (do_auth)", 401)
            }
            performDoAuth()
            profileObj = runCatching { fetchProfileObject() }.getOrNull()
            if (profileObj != null && profileObj.str("status") == "2") {
                throw StalkerException("Invalid login or password", 401)
            }
        }

        val accountObj = runCatching {
            val env = api("account_info", "get_main_info")
            env.optJSONObject("js")
        }.getOrNull()

        // Explicit block / disabled status from get_profile or get_main_info.
        if (profileObj != null) {
            val statusStr = profileObj.str("status")
            val blocked = profileObj.str("blocked")
            val msg = profileObj.str("msg")
            if (blocked == "1" || statusStr == "1" && msg.contains("block", ignoreCase = true)) {
                throw StalkerException("Account expired or disabled", 403)
            }
            if (msg.contains("expired", ignoreCase = true) || msg.contains("disabled", ignoreCase = true)) {
                throw StalkerException("Account expired or disabled", 403)
            }
            val tz = profileObj.str("default_timezone").ifBlank { profileObj.str("timezone") }
            if (tz.isNotBlank()) timezone = tz
        }

        val accPhone = accountObj?.str("phone").orEmpty()
        val expDate = parseExpiryEpochSeconds(
            accountObj?.str("end_date").orEmpty()
                .ifBlank { accountObj?.str("expire_date").orEmpty() }
                .ifBlank { profileObj?.str("expire_billing_date").orEmpty() }
                .ifBlank { accPhone }
        )
        val status = when {
            profileObj?.str("blocked") == "1" -> "Blocked"
            expDate > 0L && expDate * 1000L < System.currentTimeMillis() -> "Expired"
            else -> accountObj?.str("status")?.takeIf { it.isNotBlank() && it != "0" } ?: "Active"
        }
        if (status == "Expired" || status == "Blocked") {
            throw StalkerException("Account expired or disabled", 403)
        }

        return AccountInfo(
            status = status,
            expDate = expDate,
            isTrial = false,
            activeCons = "",
            maxConnections = "",
            allowedFormats = "ts,m3u8",
            username = mac,
            password = config.copy(timezone = timezone).toJson(),
            serverUrl = resolvedEndpoint,
            timezone = timezone,
            userAgent = activeUa
        )
    }

    private fun derivedSn(): String = config.serialNumber.ifBlank { md5Hex(mac).take(13).uppercase(Locale.ROOT) }
    private fun derivedDeviceId(): String = config.deviceId.ifBlank { sha256Hex(mac).uppercase(Locale.ROOT) }
    private fun derivedDeviceId2(): String = config.deviceId2.ifBlank { sha256Hex(mac + derivedSn()).uppercase(Locale.ROOT) }

    private fun performDoAuth() {
        val env = api(
            "stb",
            "do_auth",
            mapOf(
                "login" to config.login,
                "password" to config.password,
                "device_id" to derivedDeviceId(),
                "device_id2" to derivedDeviceId2()
            )
        )
        val jsAny = env.opt("js")
        val ok = when (jsAny) {
            is Boolean -> jsAny
            is Number -> jsAny.toInt() != 0
            is String -> jsAny == "1" || jsAny.equals("true", ignoreCase = true)
            is JSONObject -> jsAny.str("status") != "1" && !isTruthy(jsAny.opt("blocked"))
            else -> false
        }
        if (!ok) {
            throw StalkerException("Invalid login or password", 401)
        }
    }

    private fun fetchProfileObject(): JSONObject? {
        val sn = derivedSn()
        val devId = derivedDeviceId()
        val devId2 = derivedDeviceId2()
        val hw2 = sha1Hex(mac)
        val sig = config.signature.ifBlank { sha256Hex(handshakeRandom + sn + mac).uppercase(Locale.ROOT) }
        val params = LinkedHashMap<String, String>()
        params["hd"] = "1"
        params["ver"] = modelSpec.verDescription
        params["num_banks"] = "2"
        params["sn"] = sn
        params["stb_type"] = modelSpec.model
        params["client_type"] = "STB"
        params["image_version"] = modelSpec.imageVersion
        params["video_out"] = "hdmi"
        params["device_id"] = devId
        params["device_id2"] = devId2
        params["signature"] = sig
        params["auth_second_step"] = "1"
        params["hw_version"] = modelSpec.hwVersion
        params["not_valid_token"] = "0"
        params["metrics"] = JSONObject().apply {
            put("mac", mac)
            put("sn", sn)
            put("model", modelSpec.model)
            put("type", "STB")
            put("uid", "")
            if (handshakeRandom.isNotBlank()) put("random", handshakeRandom)
        }.toString()
        params["hw_version_2"] = hw2
        params["api_signature"] = "262"
        params["prehash"] = "0"
        params["timestamp"] = (System.currentTimeMillis() / 1000L).toString()
        return api("stb", "get_profile", params).optJSONObject("js")
    }

    fun handshake(): String {
        synchronized(tokenLock) {
            var lastErr: Exception? = null
            // Strict Stalker/Ministra clones verify prehash = sha1(previousToken) when renewing a session.
            val prehash = if (token.isNotBlank()) sha1Hex(token) else "0"
            for (ua in uaCandidates()) {
                try {
                    val body = executeRaw(resolvedEndpoint, "stb", "handshake", mapOf("token" to token, "prehash" to prehash), ua, includeAuth = false)
                    val (next, rnd) = extractHandshake(body)
                    if (next.isNotBlank()) {
                        token = next
                        if (rnd.isNotBlank()) handshakeRandom = rnd
                        activeUa = ua
                        return next
                    }
                    lastErr = StalkerException("Invalid Stalker handshake response")
                } catch (e: StalkerException) {
                    lastErr = e
                    if (e.httpCode == 401 || e.httpCode == 404) throw e
                }
            }
            throw lastErr ?: StalkerException("Handshake failed")
        }
    }

    /** Headers required by strict Stalker CDN/proxy servers on the actual media stream request. */
    fun streamHeaders(): Map<String, String> = mapOf(
        "Referer" to refererFor(resolvedEndpoint),
        "Cookie" to "mac=${enc(mac)}; stb_lang=en; timezone=${enc(timezone)}"
    )

    /** Lightweight watchdog keepalive (`cur_play_type`: 1=Live, 2=VOD) to prevent session drops mid-stream. */
    fun sendWatchdog(isLive: Boolean) {
        if (token.isBlank()) return
        runCatching {
            api(
                "watchdog",
                "get_events",
                mapOf(
                    "cur_play_type" to if (isLive) "1" else "2",
                    "event_active_id" to "0",
                    "init" to "0"
                )
            )
        }
    }

    private fun ensureToken() {
        if (token.isBlank()) handshake()
    }

    private fun uaCandidates(): List<String> =
        if (customUa) listOf(activeUa) else (listOf(activeUa) + FALLBACK_USER_AGENTS).distinct()

    private fun refererFor(endpoint: String): String {
        val u = endpoint.toHttpUrlOrNull() ?: return endpoint
        return "${u.scheme}://${u.host}${if (u.port != 80 && u.port != 443) ":${u.port}" else ""}/c/"
    }

    private fun buildUrl(
        endpoint: String,
        type: String,
        action: String,
        extra: Map<String, String>
    ): String {
        val sb = StringBuilder(endpoint)
        sb.append(if (endpoint.contains('?')) '&' else '?')
        sb.append("type=").append(enc(type))
        sb.append("&action=").append(enc(action))
        for ((k, v) in extra) {
            sb.append('&').append(enc(k)).append('=').append(enc(v))
        }
        sb.append("&JsHttpRequest=1-xml")
        return sb.toString()
    }

    private fun executeRaw(
        endpoint: String,
        type: String,
        action: String,
        extra: Map<String, String>,
        ua: String,
        includeAuth: Boolean
    ): String {
        val url = buildUrl(endpoint, type, action, extra)
        val cookie = "mac=${enc(mac)}; stb_lang=en; timezone=${enc(timezone)}"
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("X-User-Agent", "Model: ${modelSpec.model}; Link: Ethernet")
            .header("Accept", "*/*")
            .header("Cookie", cookie)
            .header("Referer", refererFor(endpoint))
        if (includeAuth && token.isNotBlank()) {
            rb.header("Authorization", "Bearer $token")
        }
        http.newCall(rb.build()).execute().use { resp ->
            val raw = stripBom(resp.body?.string().orEmpty())
            val finalUrl = resp.request.url.toString()
            if (!resp.isSuccessful) {
                val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()
                if (resp.code == 429 && retryAfter != null && retryAfter > 0L) {
                    throw RetryAfterException("HTTP 429", 429, (retryAfter * 1000L).coerceAtMost(5000L))
                }
                throw StalkerException("HTTP ${resp.code}", resp.code)
            }
            // Persist endpoint redirect when server moved from http -> https or /portal.php -> /server/load.php.
            val cleanFinal = finalUrl.substringBefore('?')
            if (cleanFinal.endsWith(".php") && cleanFinal != endpoint) {
                resolvedEndpoint = cleanFinal
            }
            if (raw.isEmpty()) throw StalkerException("Empty server response")
            if (isAuthFailure(raw)) throw StalkerException("Authorization failed", 401)
            return raw
        }
    }

    private class RetryAfterException(message: String, code: Int, val waitMs: Long) : StalkerException(message, code)

    internal fun api(
        type: String,
        action: String,
        extra: Map<String, String> = emptyMap(),
        retryOnAuth: Boolean = true
    ): JSONObject {
        ensureToken()
        var refreshed = false
        var attempt = 0
        while (true) {
            try {
                val raw = executeRaw(resolvedEndpoint, type, action, extra, activeUa, includeAuth = true)
                return parseEnvelope(raw)
            } catch (e: StalkerException) {
                val authErr = e.httpCode == 401 || e.httpCode == 403 || isAuthFailure(e.message.orEmpty())
                if (authErr && retryOnAuth && !refreshed) {
                    refreshed = true
                    handshake()
                    continue
                }
                val transient = e.httpCode == 429 || e.httpCode in 500..504
                if (transient && attempt < 2) {
                    val wait = if (e is RetryAfterException) e.waitMs else retryDelayMs * (attempt + 1)
                    if (wait > 0) Thread.sleep(wait)
                    attempt++
                    continue
                }
                throw e
            } catch (e: IOException) {
                if (attempt < 2) {
                    val wait = retryDelayMs * (attempt + 1)
                    if (wait > 0) Thread.sleep(wait)
                    attempt++
                    continue
                }
                throw e
            }
        }
    }

    // -----------------------------------------------------------------------
    // Pagination helper (safe against missing total_items, repeating pages, 429)
    // -----------------------------------------------------------------------

    private fun fetchAllPages(
        type: String,
        action: String,
        baseParams: Map<String, String>,
        maxPages: Int = maxPagesHard,
        onProgress: ((current: Int, total: Int) -> Unit)? = null,
        onPage: ((items: List<JSONObject>, total: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var page = 1
        var expectedTotal = 0
        var pageSize = 0
        var prevFirstSig = ""
        val seenIds = HashSet<String>()
        val limitPages = maxPages.coerceIn(1, maxPagesHard)

        while (page <= limitPages) {
            if (isCancelled()) break
            if (page > 1 && pageDelayMs > 0L) Thread.sleep(pageDelayMs)
            val params = LinkedHashMap(baseParams)
            params["p"] = page.toString()
            val env = api(type, action, params)
            val (items, totalItems, maxPageItems) = extractListPayload(env)
            if (items.isEmpty()) break

            if (totalItems > 0) expectedTotal = totalItems
            if (pageSize <= 0) {
                pageSize = when {
                    maxPageItems > 0 -> maxPageItems
                    else -> items.size.coerceAtLeast(1)
                }
            }

            // Detect buggy servers that keep repeating page 1 / previous page forever.
            val firstSig = itemSignature(items.first()) + "#" + items.size + "#" + itemSignature(items.last())
            if (firstSig == prevFirstSig) break
            prevFirstSig = firstSig

            val pageAdded = ArrayList<JSONObject>(items.size)
            for (obj in items) {
                val id = obj.str("id").ifBlank { obj.str("ch_id") }.ifBlank { obj.str("cmd") }
                if (id.isNotBlank()) {
                    if (seenIds.add(id)) {
                        out.add(obj)
                        pageAdded.add(obj)
                    }
                } else {
                    out.add(obj)
                    pageAdded.add(obj)
                }
            }
            if (pageAdded.isNotEmpty()) {
                onPage?.invoke(pageAdded, expectedTotal)
            }
            onProgress?.invoke(out.size, expectedTotal)

            if (pageAdded.isEmpty()) break
            if (expectedTotal > 0 && out.size >= expectedTotal) break
            if (maxPageItems > 0 && items.size < maxPageItems) break
            if (expectedTotal <= 0 && items.size < pageSize) break
            page++
        }
        return out
    }

    private fun stalkerSortParam(sortBy: String): String = when (sortBy.lowercase(Locale.ROOT)) {
        "name" -> "name"
        "rating" -> "rating"
        else -> "added"
    }

    // -----------------------------------------------------------------------
    // Live TV
    // -----------------------------------------------------------------------

    fun liveCategories(): List<StalkerCategory> {
        val env = api("itv", "get_genres")
        val arr = extractArray(env)
        val out = ArrayList<StalkerCategory>(arr.size)
        for (obj in arr) {
            val id = obj.str("id")
            if (id.isBlank() || id == "*") continue
            val name = obj.str("title").ifBlank { obj.str("name") }.ifBlank { "Category $id" }
            val censored = isTruthy(obj.opt("censored"))
            out.add(StalkerCategory(id = id, name = name, censored = censored))
        }
        return out
    }

    fun liveStreams(
        categories: List<StalkerCategory>,
        onProgress: ((current: Int, total: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): List<StalkerLiveStream> {
        val rawItems = try {
            val env = api("itv", "get_all_channels")
            val payload = extractListPayload(env)
            // Some clones return only 1 page (e.g. 14 items) from get_all_channels with a larger total_items.
            if (payload.totalItems > payload.first.size && payload.first.size <= 50) emptyList() else payload.first
        } catch (_: Exception) {
            emptyList()
        }.ifEmpty {
            val all = fetchAllPages(
                type = "itv",
                action = "get_ordered_list",
                baseParams = mapOf("genre" to "*", "fav" to "0", "sortby" to "number", "hd" to "0"),
                onProgress = onProgress,
                isCancelled = isCancelled
            )
            if (all.isNotEmpty() || categories.isEmpty()) {
                all
            } else {
                val perCat = ArrayList<JSONObject>()
                val seen = HashSet<String>()
                for (cat in categories) {
                    if (isCancelled()) break
                    val catItems = runCatching {
                        fetchAllPages(
                            type = "itv",
                            action = "get_ordered_list",
                            baseParams = mapOf("genre" to cat.id, "fav" to "0", "sortby" to "number", "hd" to "0"),
                            isCancelled = isCancelled
                        )
                    }.getOrDefault(emptyList())
                    for (obj in catItems) {
                        val id = obj.str("id").ifBlank { obj.str("ch_id") }
                        if (id.isBlank() || seen.add(id)) {
                            if (obj.str("tv_genre_id").isBlank()) obj.put("tv_genre_id", cat.id)
                            perCat.add(obj)
                        }
                    }
                    onProgress?.invoke(perCat.size, 0)
                }
                perCat
            }
        }
        return rawItems.mapIndexedNotNull { idx, obj -> parseLive(obj, idx + 1) }
    }

    private fun parseLive(obj: JSONObject, fallbackNum: Int): StalkerLiveStream? {
        val id = obj.str("id").ifBlank { obj.str("ch_id") }
        if (id.isBlank()) return null
        val name = obj.str("name").ifBlank { obj.str("title") }.ifBlank { "Channel $id" }
        val rawLogo = obj.str("logo").ifBlank { obj.str("icon") }
        val logo = if (rawLogo.isBlank()) "" else resolveMediaUrl(resolvedEndpoint, rawLogo)
        val catId = obj.str("tv_genre_id").ifBlank { obj.str("genre_id") }.ifBlank { obj.str("category_id") }
        val num = obj.long("number", fallbackNum.toLong()).toInt()
        val cmd = obj.str("cmd")
        val tvArchive = isTruthy(obj.opt("enable_tv_archive")) || isTruthy(obj.opt("tv_archive"))
        val tvArchiveDur = obj.long("tv_archive_duration", 0L).toInt()
        val isAdult = isTruthy(obj.opt("censored")) || isTruthy(obj.opt("locked"))
        return StalkerLiveStream(
            streamId = id,
            name = name,
            icon = logo,
            categoryId = catId,
            num = num,
            cmd = cmd,
            tvArchive = tvArchive,
            tvArchiveDuration = tvArchiveDur,
            isAdult = isAdult
        )
    }

    // -----------------------------------------------------------------------
    // VOD Movies
    // -----------------------------------------------------------------------

    fun movieCategories(): List<StalkerCategory> {
        val env = api("vod", "get_categories")
        return parseCategories(extractArray(env))
    }

    fun moviePage(
        categoryId: String,
        page: Int,
        sortBy: String = "added",
        search: String = ""
    ): StalkerPage<StalkerVodItem> {
        val cat = categoryId.ifBlank { "*" }
        val params = LinkedHashMap<String, String>()
        params["category"] = cat
        params["fav"] = "0"
        params["sortby"] = stalkerSortParam(sortBy)
        params["hd"] = "0"
        if (search.isNotBlank()) params["search"] = search.trim()
        params["p"] = page.coerceAtLeast(1).toString()
        val env = api("vod", "get_ordered_list", params)
        val (objs, total, maxPage) = extractListPayload(env)
        val offset = (page.coerceAtLeast(1) - 1) * maxPage.coerceAtLeast(objs.size.coerceAtLeast(1))
        val parsed = objs.mapIndexedNotNull { idx, obj ->
            if (cat != "*" && obj.str("category_id").isBlank()) obj.put("category_id", cat)
            parseVod(obj, offset + idx + 1)
        }
        return StalkerPage(parsed, total, maxPage)
    }

    fun movieAndLegacySeriesItems(
        categories: List<StalkerCategory>,
        maxPages: Int = maxPagesHard,
        onProgress: ((current: Int, total: Int) -> Unit)? = null,
        onPageBatch: ((items: List<StalkerVodItem>, total: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): List<StalkerVodItem> {
        var batchNum = 0
        val allRaw = fetchAllPages(
            type = "vod",
            action = "get_ordered_list",
            baseParams = mapOf("category" to "*", "fav" to "0", "sortby" to "added", "hd" to "0"),
            maxPages = maxPages,
            onProgress = onProgress,
            onPage = onPageBatch?.let { cb ->
                { pageObjs, total ->
                    val parsed = pageObjs.mapIndexedNotNull { idx, obj -> parseVod(obj, batchNum + idx + 1) }
                    batchNum += pageObjs.size
                    if (parsed.isNotEmpty()) cb(parsed, total)
                }
            },
            isCancelled = isCancelled
        )
        val rawItems = if (allRaw.isNotEmpty() || categories.isEmpty()) {
            allRaw
        } else {
            val perCat = ArrayList<JSONObject>()
            val seen = HashSet<String>()
            var fetchedPages = 0
            for (cat in categories) {
                if (isCancelled() || fetchedPages >= maxPages) break
                val remaining = (maxPages - fetchedPages).coerceAtLeast(1)
                val catItems = runCatching {
                    fetchAllPages(
                        type = "vod",
                        action = "get_ordered_list",
                        baseParams = mapOf("category" to cat.id, "fav" to "0", "sortby" to "added", "hd" to "0"),
                        maxPages = remaining,
                        isCancelled = isCancelled
                    )
                }.getOrDefault(emptyList())
                fetchedPages += (catItems.size / 14).coerceAtLeast(1)
                val added = ArrayList<JSONObject>(catItems.size)
                for (obj in catItems) {
                    val id = obj.str("id")
                    if (id.isBlank() || seen.add(id)) {
                        if (obj.str("category_id").isBlank()) obj.put("category_id", cat.id)
                        perCat.add(obj)
                        added.add(obj)
                    }
                }
                if (added.isNotEmpty() && onPageBatch != null) {
                    val parsed = added.mapIndexedNotNull { idx, obj -> parseVod(obj, batchNum + idx + 1) }
                    batchNum += added.size
                    if (parsed.isNotEmpty()) onPageBatch(parsed, 0)
                }
                onProgress?.invoke(perCat.size, 0)
            }
            perCat
        }
        return rawItems.mapIndexedNotNull { idx, obj -> parseVod(obj, idx + 1) }
    }

    private fun parseVod(obj: JSONObject, fallbackNum: Int): StalkerVodItem? {
        val id = obj.str("id")
        if (id.isBlank()) return null
        val rawName = obj.str("name")
        val name = if (rawName.isBlank() || rawName == "video_name_format") {
            obj.str("o_name").ifBlank { "Title $id" }
        } else rawName
        val rawIcon = listOf("screenshot_uri", "poster", "logo")
            .firstNotNullOfOrNull { key ->
                val v = obj.opt(key)
                if (v is String && v.isNotBlank() && !v.equals("false", true) && !v.equals("null", true)) v else null
            }.orEmpty()
        val icon = if (rawIcon.isBlank()) "" else resolveMediaUrl(resolvedEndpoint, rawIcon)
        val catId = obj.str("category_id").ifBlank { obj.str("genre_id") }
        val cmd = obj.str("cmd")
        val rating = obj.str("rating_imdb").ifBlank { obj.str("rating_kinopoisk") }.ifBlank { obj.str("rating") }
        val added = obj.str("added")
        val releaseDate = obj.str("year").ifBlank { obj.str("release_date") }
        val isSeries = isTruthy(obj.opt("is_series")) || hasNonEmptySeriesArray(obj)
        val isAdult = isTruthy(obj.opt("censored")) || isTruthy(obj.opt("locked"))
        return StalkerVodItem(
            streamId = id,
            name = name,
            icon = icon,
            categoryId = catId,
            containerExtension = inferExtension(obj.str("path").ifBlank { cmd }),
            rating = rating,
            added = added,
            tmdbId = obj.str("tmdb_id"),
            num = fallbackNum,
            cmd = cmd,
            plot = obj.str("description").ifBlank { obj.str("plot") },
            cast = obj.str("actors").ifBlank { obj.str("cast") },
            director = obj.str("director"),
            genre = obj.str("genres_str").ifBlank { obj.str("genre") },
            releaseDate = releaseDate,
            duration = obj.str("time").ifBlank { obj.str("duration") },
            backdrop = icon,
            isSeries = isSeries,
            isAdult = isAdult
        )
    }

    fun vodInfo(movieId: String): XtVodInfo? {
        val env = api(
            "vod",
            "get_ordered_list",
            mapOf("movie_id" to movieId, "season_id" to "0", "episode_id" to "0")
        )
        val items = extractListPayload(env).first
        val obj = items.firstOrNull() ?: env.optJSONObject("js") ?: return null
        return XtVodInfo(
            plot = obj.str("description").ifBlank { obj.str("plot") },
            cast = obj.str("actors").ifBlank { obj.str("cast") },
            director = obj.str("director"),
            genre = obj.str("genres_str").ifBlank { obj.str("genre") },
            releaseDate = obj.str("year").ifBlank { obj.str("release_date") },
            duration = obj.str("time").ifBlank { obj.str("duration") },
            rating = obj.str("rating_imdb").ifBlank { obj.str("rating_kinopoisk") }.ifBlank { obj.str("rating") },
            backdrop = obj.str("screenshot_uri").let { if (it.isBlank()) "" else resolveMediaUrl(resolvedEndpoint, it) },
            trailer = "",
            containerExtension = inferExtension(obj.str("path").ifBlank { obj.str("cmd") })
        )
    }

    // -----------------------------------------------------------------------
    // Series (modern Ministra `type=series` + legacy `type=vod` fallback)
    // -----------------------------------------------------------------------

    fun seriesCategories(): List<StalkerCategory> {
        return try {
            val env = api("series", "get_categories")
            parseCategories(extractArray(env))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun seriesPage(
        categoryId: String,
        page: Int,
        sortBy: String = "added",
        search: String = ""
    ): StalkerPage<StalkerVodItem> {
        val cat = categoryId.ifBlank { "*" }
        val params = LinkedHashMap<String, String>()
        params["category"] = cat
        params["fav"] = "0"
        params["sortby"] = stalkerSortParam(sortBy)
        params["hd"] = "0"
        if (search.isNotBlank()) params["search"] = search.trim()
        params["p"] = page.coerceAtLeast(1).toString()
        val env = api("series", "get_ordered_list", params)
        val (objs, total, maxPage) = extractListPayload(env)
        val offset = (page.coerceAtLeast(1) - 1) * maxPage.coerceAtLeast(objs.size.coerceAtLeast(1))
        val parsed = objs.mapIndexedNotNull { idx, obj ->
            if (cat != "*" && obj.str("category_id").isBlank()) obj.put("category_id", cat)
            parseVod(obj, offset + idx + 1)?.copy(isSeries = true)
        }
        return StalkerPage(parsed, total, maxPage)
    }

    fun seriesStreams(
        categories: List<StalkerCategory>,
        maxPages: Int = maxPagesHard,
        onProgress: ((current: Int, total: Int) -> Unit)? = null,
        onPageBatch: ((items: List<StalkerVodItem>, total: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false }
    ): List<StalkerVodItem> {
        var batchNum = 0
        val allRaw = try {
            fetchAllPages(
                type = "series",
                action = "get_ordered_list",
                baseParams = mapOf("category" to "*", "fav" to "0", "sortby" to "added", "hd" to "0"),
                maxPages = maxPages,
                onProgress = onProgress,
                onPage = onPageBatch?.let { cb ->
                    { pageObjs, total ->
                        val parsed = pageObjs.mapIndexedNotNull { idx, obj ->
                            parseVod(obj, batchNum + idx + 1)?.copy(isSeries = true)
                        }
                        batchNum += pageObjs.size
                        if (parsed.isNotEmpty()) cb(parsed, total)
                    }
                },
                isCancelled = isCancelled
            )
        } catch (_: Exception) {
            emptyList()
        }
        val rawItems = if (allRaw.isNotEmpty() || categories.isEmpty()) {
            allRaw
        } else {
            val perCat = ArrayList<JSONObject>()
            val seen = HashSet<String>()
            var fetchedPages = 0
            for (cat in categories) {
                if (isCancelled() || fetchedPages >= maxPages) break
                val remaining = (maxPages - fetchedPages).coerceAtLeast(1)
                val catItems = runCatching {
                    fetchAllPages(
                        type = "series",
                        action = "get_ordered_list",
                        baseParams = mapOf("category" to cat.id, "fav" to "0", "sortby" to "added", "hd" to "0"),
                        maxPages = remaining,
                        isCancelled = isCancelled
                    )
                }.getOrDefault(emptyList())
                fetchedPages += (catItems.size / 14).coerceAtLeast(1)
                val added = ArrayList<JSONObject>(catItems.size)
                for (obj in catItems) {
                    val id = obj.str("id")
                    if (id.isBlank() || seen.add(id)) {
                        if (obj.str("category_id").isBlank()) obj.put("category_id", cat.id)
                        perCat.add(obj)
                        added.add(obj)
                    }
                }
                if (added.isNotEmpty() && onPageBatch != null) {
                    val parsed = added.mapIndexedNotNull { idx, obj ->
                        parseVod(obj, batchNum + idx + 1)?.copy(isSeries = true)
                    }
                    batchNum += added.size
                    if (parsed.isNotEmpty()) onPageBatch(parsed, 0)
                }
                onProgress?.invoke(perCat.size, 0)
            }
            perCat
        }
        return rawItems.mapIndexedNotNull { idx, obj -> parseVod(obj, idx + 1)?.copy(isSeries = true) }
    }

    /**
     * Fetches seasons and episodes for a series. Supports:
     * 1. Modern Ministra `type=series` nested `season -> episode` pagination
     * 2. Legacy Stalker 5.2 `type=vod` with `cmd: null` episodes
     * 3. Inline `series: [1, 2, 3, ...]` episode number arrays on season objects
     */
    fun seriesEpisodes(seriesId: String, storedHint: String = ""): List<StalkerEpisode> {
        val preferType = when {
            storedHint.startsWith("vod:") -> "vod"
            storedHint.startsWith("series:") -> "series"
            config.portalType == "vod" -> "vod"
            else -> "series"
        }
        val types = if (preferType == "series") listOf("series", "vod") else listOf("vod", "series")
        val parentCmd = storedHint.substringAfter(':', "")

        for (portalType in types) {
            val topLevel = runCatching {
                fetchAllPages(
                    type = portalType,
                    action = "get_ordered_list",
                    baseParams = mapOf("movie_id" to seriesId, "season_id" to "0", "episode_id" to "0")
                )
            }.getOrDefault(emptyList())
            if (topLevel.isEmpty()) continue

            val episodes = ArrayList<StalkerEpisode>()
            val hasSeasons = topLevel.any { isTruthy(it.opt("is_season")) || it.str("season_number").isNotBlank() && !isTruthy(it.opt("is_episode")) }

            if (hasSeasons) {
                topLevel.forEachIndexed { sIdx, seasonObj ->
                    val seasonId = seasonObj.str("id").ifBlank { seasonObj.str("season_id") }
                    val seasonNum = seasonObj.str("season_number").toIntOrNull()
                        ?: extractTrailingNumber(seasonObj.str("name"))
                        ?: (sIdx + 1)
                    val inlineSeries = seasonObj.optJSONArray("series")
                    val seasonCmd = seasonObj.str("cmd").ifBlank { parentCmd }
                    if (inlineSeries != null && inlineSeries.length() > 0) {
                        for (i in 0 until inlineSeries.length()) {
                            val epNum = inlineSeries.optInt(i, i + 1)
                            val desc = encodeEpisodeCmd(
                                StalkerEpisodeDescriptor(
                                    type = portalType,
                                    videoId = seriesId,
                                    seasonId = seasonId,
                                    episodeId = "${seriesId}_${seasonNum}_$epNum",
                                    seriesNumber = epNum,
                                    parentCmd = seasonCmd
                                )
                            )
                            episodes.add(
                                StalkerEpisode(
                                    season = seasonNum,
                                    episode = epNum,
                                    episodeId = "${seriesId}_${seasonNum}_$epNum",
                                    title = "Episode $epNum",
                                    containerExtension = inferExtension(seasonCmd),
                                    durationSecs = 0,
                                    plot = seasonObj.str("description"),
                                    icon = resolveMediaUrl(resolvedEndpoint, seasonObj.str("screenshot_uri")),
                                    rating = "",
                                    cmd = desc
                                )
                            )
                        }
                    } else {
                        val seasonEps = runCatching {
                            fetchAllPages(
                                type = portalType,
                                action = "get_ordered_list",
                                baseParams = mapOf("movie_id" to seriesId, "season_id" to seasonId, "episode_id" to "0")
                            )
                        }.getOrDefault(emptyList())
                        seasonEps.forEachIndexed { eIdx, epObj ->
                            episodes.add(parseEpisode(portalType, seriesId, seasonId, seasonNum, eIdx + 1, epObj, seasonCmd))
                        }
                    }
                }
            } else {
                // Direct episode list or inline series array on a single VOD item.
                topLevel.forEachIndexed { idx, obj ->
                    val inlineSeries = obj.optJSONArray("series")
                    val objCmd = obj.str("cmd").ifBlank { parentCmd }
                    if (inlineSeries != null && inlineSeries.length() > 0) {
                        val sNum = obj.str("season_number").toIntOrNull() ?: 1
                        for (i in 0 until inlineSeries.length()) {
                            val epNum = inlineSeries.optInt(i, i + 1)
                            val desc = encodeEpisodeCmd(
                                StalkerEpisodeDescriptor(
                                    type = portalType,
                                    videoId = seriesId,
                                    seasonId = obj.str("season_id").ifBlank { "0" },
                                    episodeId = "${seriesId}_${sNum}_$epNum",
                                    seriesNumber = epNum,
                                    parentCmd = objCmd
                                )
                            )
                            episodes.add(
                                StalkerEpisode(
                                    season = sNum,
                                    episode = epNum,
                                    episodeId = "${seriesId}_${sNum}_$epNum",
                                    title = "Episode $epNum",
                                    containerExtension = inferExtension(objCmd),
                                    durationSecs = 0,
                                    plot = obj.str("description"),
                                    icon = resolveMediaUrl(resolvedEndpoint, obj.str("screenshot_uri")),
                                    rating = "",
                                    cmd = desc
                                )
                            )
                        }
                    } else {
                        val seasonNum = obj.str("season_number").toIntOrNull()
                            ?: extractSeasonFromTitle(obj.str("name"))
                            ?: 1
                        episodes.add(parseEpisode(portalType, seriesId, obj.str("season_id").ifBlank { "0" }, seasonNum, idx + 1, obj, objCmd))
                    }
                }
            }
            if (episodes.isNotEmpty()) return episodes
        }
        return emptyList()
    }

    private fun parseEpisode(
        portalType: String,
        seriesId: String,
        seasonId: String,
        seasonNum: Int,
        fallbackEpNum: Int,
        obj: JSONObject,
        fallbackCmd: String
    ): StalkerEpisode {
        val epId = obj.str("id").ifBlank { "${seriesId}_${seasonNum}_$fallbackEpNum" }
        val epNum = obj.str("series_number").toIntOrNull()
            ?: obj.str("episode_number").toIntOrNull()
            ?: extractEpisodeFromTitle(obj.str("name"))
            ?: fallbackEpNum
        val rawCmd = obj.str("cmd")
        val cmd = if (rawCmd.isNotBlank() && !rawCmd.equals("null", ignoreCase = true)) {
            encodeEpisodeCmd(
                StalkerEpisodeDescriptor(
                    type = portalType,
                    videoId = seriesId,
                    seasonId = seasonId,
                    episodeId = epId,
                    seriesNumber = epNum,
                    parentCmd = rawCmd
                )
            )
        } else {
            // Stalker 5.2+ quirk: episodes return cmd=null and must pass parentCmd + series number to create_link.
            encodeEpisodeCmd(
                StalkerEpisodeDescriptor(
                    type = portalType,
                    videoId = seriesId,
                    seasonId = seasonId,
                    episodeId = epId,
                    seriesNumber = epNum,
                    parentCmd = fallbackCmd.ifBlank { "/media/file_$epId.mpg" }
                )
            )
        }
        val title = obj.str("name").ifBlank { "Episode $epNum" }
        val iconRaw = obj.str("screenshot_uri").ifBlank { obj.str("logo") }
        val icon = if (iconRaw.isBlank()) "" else resolveMediaUrl(resolvedEndpoint, iconRaw)
        val durSecs = XtreamClient.parseDurationToSecs(obj.str("duration").ifBlank { obj.str("time") })
        return StalkerEpisode(
            season = seasonNum,
            episode = epNum,
            episodeId = epId,
            title = title,
            containerExtension = inferExtension(rawCmd.ifBlank { fallbackCmd }),
            durationSecs = durSecs,
            plot = obj.str("description").ifBlank { obj.str("plot") },
            icon = icon,
            rating = obj.str("rating_imdb").ifBlank { obj.str("rating") },
            cmd = cmd
        )
    }

    // -----------------------------------------------------------------------
    // Playback URL resolution (`create_link`)
    // -----------------------------------------------------------------------

    fun createLink(kind: String, rawCmd: String, streamId: String = ""): String =
        createPlayLink(kind, rawCmd, streamId).url

    fun createPlayLink(kind: String, rawCmd: String, streamId: String = ""): StalkerPlayLink {
        val desc = decodeEpisodeCmd(rawCmd)
        val portalType: String
        val cmdToSend: String
        val seriesArg: String

        if (desc != null) {
            portalType = desc.type.ifBlank { "series" }
            cmdToSend = desc.parentCmd.ifBlank { "/media/file_${desc.episodeId}.mpg" }
            seriesArg = desc.seriesNumber.coerceAtLeast(1).toString()
        } else {
            portalType = when (kind) {
                "live" -> "itv"
                "movie" -> "vod"
                else -> "series"
            }
            cmdToSend = rawCmd.trim()
            seriesArg = ""
        }

        // Some Ministra 5.6 / XUI.one builds reject direct URLs on itv/vod create_link with
        // error="link_fault" OR return HTTP 200 with js.id=null and empty `stream=` in play/live.php.
        // Prefer `ffrt http://localhost/ch/<id>` first when live rawCmd already looks like a play/live.php URL.
        val cmdAttempts = LinkedHashSet<String>()
        val isLivePlayUrl = kind == "live" && desc == null && streamId.isNotBlank() &&
            cmdToSend.contains("/play/live.php", ignoreCase = true)
        if (isLivePlayUrl) cmdAttempts.add("ffrt http://localhost/ch/$streamId")
        if (cmdToSend.isNotBlank()) cmdAttempts.add(cmdToSend)
        if (desc == null && streamId.isNotBlank()) {
            when (kind) {
                "live" -> cmdAttempts.add("ffrt http://localhost/ch/$streamId")
                "movie" -> cmdAttempts.add("/media/$streamId.mpg")
            }
        }

        // XUI.one / Stalker portals list series under `type=series` but return an empty body on
        // `type=series&action=create_link`; they require `type=vod&action=create_link`.
        val typeAttempts = if (desc != null || kind == "episode") {
            listOf(portalType, "vod").distinct()
        } else {
            listOf(portalType)
        }

        var lastError: Exception? = null
        for (attemptType in typeAttempts) {
            for (attemptCmd in cmdAttempts) {
                val extra = LinkedHashMap<String, String>()
                extra["cmd"] = attemptCmd
                extra["series"] = seriesArg
                extra["forced_storage"] = ""
                extra["disable_ad"] = "0"
                extra["download"] = "0"
                try {
                    val env = api(attemptType, "create_link", extra)
                    val js = env.optJSONObject("js")
                    val errStr = js?.str("error").orEmpty()
                    val outCmd = js?.str("cmd").orEmpty()
                        .ifBlank { env.opt("js")?.let { if (it is String) it else "" }.orEmpty() }
                    if (outCmd.isNotBlank() && errStr.isBlank()) {
                        val cleaned = cleanCmd(outCmd)
                        if (cleaned.isNotBlank()) {
                            val resolved = resolveMediaUrl(resolvedEndpoint, cleaned)
                            val jsIdMissing = kind == "live" && streamId.isNotBlank() &&
                                js != null && js.has("id") && js.str("id").isBlank() &&
                                resolved.contains("/play/live.php", ignoreCase = true)
                            if (isBrokenPlayLink(resolved) || jsIdMissing) {
                                lastError = StalkerException("Portal returned empty stream parameter")
                                continue
                            }
                            val subs = parseSubtitles(js?.optJSONArray("subtitles"))
                            return StalkerPlayLink(resolved, subs)
                        }
                    }
                    if (errStr.isNotBlank()) lastError = StalkerException("Portal error: $errStr")
                } catch (e: Exception) {
                    lastError = e
                }
            }
        }

        val cleanedFallback = cleanCmd(cmdToSend)
        if (isDirectlyPlayableUrl(cleanedFallback) && !isBrokenPlayLink(cleanedFallback)) {
            return StalkerPlayLink(cleanedFallback)
        }
        throw lastError ?: StalkerException("Empty stream URL from portal")
    }

    private fun parseSubtitles(arr: JSONArray?): List<StalkerSubtitle> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<StalkerSubtitle>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) ?: continue
            when (item) {
                is JSONObject -> {
                    val rawUrl = item.str("url").ifBlank { item.str("file") }.ifBlank { item.str("src") }
                    if (rawUrl.isBlank()) continue
                    val resolved = resolveMediaUrl(resolvedEndpoint, rawUrl)
                    val lang = item.str("lang").ifBlank { item.str("language") }
                    val label = item.str("name").ifBlank { item.str("label") }.ifBlank { lang }
                    out.add(StalkerSubtitle(resolved, lang, label))
                }
                is String -> {
                    if (item.isNotBlank()) out.add(StalkerSubtitle(resolveMediaUrl(resolvedEndpoint, item)))
                }
            }
        }
        return out
    }

    fun timeshiftUrl(channelId: String, startUtcMs: Long, durationMinutes: Int): String {
        val startSec = (startUtcMs / 1000L).coerceAtLeast(0L)
        val cmd = "auto /media/$channelId.mpg"
        val env = api(
            "tv_archive",
            "create_link",
            mapOf(
                "cmd" to cmd,
                "forced_storage" to "undefined",
                "disable_ad" to "0",
                "ch_id" to channelId,
                "start" to startSec.toString(),
                "duration" to durationMinutes.coerceAtLeast(1).toString()
            )
        )
        val outCmd = env.optJSONObject("js")?.str("cmd").orEmpty()
        val cleaned = cleanCmd(outCmd)
        return if (cleaned.isNotBlank()) resolveMediaUrl(resolvedEndpoint, cleaned) else ""
    }

    // -----------------------------------------------------------------------
    // EPG
    // -----------------------------------------------------------------------

    fun shortEpg(channelId: String, limit: Int = 10): List<XtProgram> {
        val direct = runCatching {
            val env = api("itv", "get_short_epg", mapOf("ch_id" to channelId, "size" to limit.toString()))
            parseProgramObjects(extractArray(env), channelId)
        }.getOrDefault(emptyList())
        if (direct.isNotEmpty()) return direct

        // Real Ministra 5.6 portals often return empty `get_short_epg` and serve programs via `get_epg_info`.
        val now = System.currentTimeMillis()
        val cached = epgInfoCache
        val map = if (cached != null && now - cached.first < 5 * 60_000L) {
            cached.second
        } else {
            val fetched = runCatching {
                val env = api("itv", "get_epg_info", mapOf("period" to "12"))
                val data = env.optJSONObject("js")?.optJSONObject("data") ?: return@runCatching emptyMap()
                val out = HashMap<String, List<XtProgram>>()
                val keys = data.keys()
                while (keys.hasNext()) {
                    val chId = keys.next()
                    val arr = data.optJSONArray(chId) ?: continue
                    out[chId] = parseProgramObjects(jsonArrayToObjects(arr), chId)
                }
                out
            }.getOrDefault(emptyMap())
            if (fetched.isNotEmpty()) epgInfoCache = now to fetched
            fetched
        }
        return map[channelId].orEmpty().take(limit)
    }

    private fun parseProgramObjects(arr: List<JSONObject>, channelId: String): List<XtProgram> {
        val out = ArrayList<XtProgram>(arr.size)
        for (obj in arr) {
            val title = obj.str("name").ifBlank { obj.str("title") }
            if (title.isBlank()) continue
            val desc = obj.str("descr").ifBlank { obj.str("description") }
            val startMs = parseEpgTimestampMs(obj.str("start_timestamp").ifBlank { obj.str("time") })
            val endMs = parseEpgTimestampMs(obj.str("stop_timestamp").ifBlank { obj.str("time_to") })
            if (startMs > 0L) {
                out.add(
                    XtProgram(
                        title = title,
                        desc = desc,
                        startUtc = startMs,
                        endUtc = if (endMs > startMs) endMs else startMs + 3_600_000L,
                        channelId = channelId
                    )
                )
            }
        }
        return out
    }

    /**
     * Streams `type=itv&action=get_epg_info` directly through [android.util.JsonReader] so large
     * payloads (15–50 MB across thousands of channels) parse with O(1) heap usage.
     */
    fun streamEpgInfo(
        periodHours: Int = 12,
        allowedChannels: Set<String> = emptySet(),
        fromUtc: Long = 0L,
        toUtc: Long = Long.MAX_VALUE,
        onProgram: (XtProgram) -> Unit
    ): Int {
        ensureToken()
        var refreshed = false
        var attempt = 0
        while (true) {
            val extra = mapOf("period" to periodHours.coerceIn(1, 72).toString())
            val url = buildUrl(resolvedEndpoint, "itv", "get_epg_info", extra)
            val cookie = "mac=${enc(mac)}; stb_lang=en; timezone=${enc(timezone)}"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", activeUa)
                .header("X-User-Agent", "Model: ${modelSpec.model}; Link: Ethernet")
                .header("Accept", "*/*")
                .header("Cookie", cookie)
                .header("Referer", refererFor(resolvedEndpoint))
                .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }
                .build()
            try {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val code = resp.code
                        if ((code == 401 || code == 403) && !refreshed) {
                            refreshed = true
                            handshake()
                            return@use
                        }
                        if ((code == 429 || code in 500..504) && attempt < 2) {
                            if (retryDelayMs > 0L) Thread.sleep(retryDelayMs * (attempt + 1))
                            attempt++
                            return@use
                        }
                        throw StalkerException("HTTP $code", code)
                    }
                    val bodyStream = resp.body?.byteStream() ?: throw StalkerException("Empty server response")
                    val bis = BufferedInputStream(bodyStream, 64 * 1024)
                    bis.mark(256)
                    val peekBuf = ByteArray(160)
                    val peekRead = bis.read(peekBuf)
                    if (peekRead <= 0) throw StalkerException("Empty server response")
                    val peekStr = stripBom(String(peekBuf, 0, peekRead, StandardCharsets.UTF_8))
                    if (isAuthFailure(peekStr)) {
                        if (!refreshed) {
                            refreshed = true
                            handshake()
                            return@use
                        }
                        throw StalkerException("Authorization failed", 401)
                    }
                    bis.reset()
                    // Skip UTF-8 BOM if present so JsonReader starts cleanly at '{'.
                    bis.mark(4)
                    val b0 = bis.read()
                    val b1 = bis.read()
                    val b2 = bis.read()
                    if (!(b0 == 0xEF && b1 == 0xBB && b2 == 0xBF)) bis.reset()

                    return parseEpgInfoStream(bis, allowedChannels, fromUtc, toUtc, onProgram)
                }
            } catch (e: StalkerException) {
                throw e
            } catch (e: IOException) {
                if (attempt < 2) {
                    if (retryDelayMs > 0L) Thread.sleep(retryDelayMs * (attempt + 1))
                    attempt++
                    continue
                }
                throw e
            }
        }
    }

    private fun parseEpgInfoStream(
        input: BufferedInputStream,
        allowedChannels: Set<String>,
        fromUtc: Long,
        toUtc: Long,
        onProgram: (XtProgram) -> Unit
    ): Int {
        var count = 0
        val reader = android.util.JsonReader(InputStreamReader(input, StandardCharsets.UTF_8))
        reader.isLenient = true
        reader.use { r ->
            if (r.peek() != android.util.JsonToken.BEGIN_OBJECT) return 0
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() != "js") {
                    r.skipValue()
                    continue
                }
                if (r.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                    r.skipValue()
                    continue
                }
                r.beginObject()
                while (r.hasNext()) {
                    if (r.nextName() != "data") {
                        r.skipValue()
                        continue
                    }
                    if (r.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                        r.skipValue()
                        continue
                    }
                    r.beginObject()
                    while (r.hasNext()) {
                        val chId = r.nextName()
                        if ((allowedChannels.isNotEmpty() && chId !in allowedChannels) ||
                            r.peek() != android.util.JsonToken.BEGIN_ARRAY
                        ) {
                            r.skipValue()
                            continue
                        }
                        r.beginArray()
                        while (r.hasNext()) {
                            if (r.peek() != android.util.JsonToken.BEGIN_OBJECT) {
                                r.skipValue()
                                continue
                            }
                            var title = ""
                            var desc = ""
                            var startRaw = ""
                            var endRaw = ""
                            var startTs = ""
                            var endTs = ""
                            r.beginObject()
                            while (r.hasNext()) {
                                when (r.nextName()) {
                                    "name", "title" -> {
                                        val v = readScalarAsString(r)
                                        if (title.isBlank()) title = v
                                    }
                                    "descr", "description" -> {
                                        val v = readScalarAsString(r)
                                        if (desc.isBlank()) desc = v
                                    }
                                    "start_timestamp" -> startTs = readScalarAsString(r)
                                    "stop_timestamp" -> endTs = readScalarAsString(r)
                                    "time" -> startRaw = readScalarAsString(r)
                                    "time_to" -> endRaw = readScalarAsString(r)
                                    else -> r.skipValue()
                                }
                            }
                            r.endObject()
                            if (title.isBlank()) continue
                            val startMs = parseEpgTimestampMs(startTs.ifBlank { startRaw })
                            if (startMs <= 0L) continue
                            val parsedEnd = parseEpgTimestampMs(endTs.ifBlank { endRaw })
                            val endMs = if (parsedEnd > startMs) parsedEnd else startMs + 3_600_000L
                            if (endMs > fromUtc && startMs < toUtc) {
                                onProgram(
                                    XtProgram(
                                        title = title,
                                        desc = desc,
                                        startUtc = startMs,
                                        endUtc = endMs,
                                        channelId = chId
                                    )
                                )
                                count++
                            }
                        }
                        r.endArray()
                    }
                    r.endObject()
                }
                r.endObject()
            }
            r.endObject()
        }
        return count
    }

    private fun readScalarAsString(r: android.util.JsonReader): String = when (r.peek()) {
        android.util.JsonToken.NULL -> {
            r.nextNull()
            ""
        }
        android.util.JsonToken.BOOLEAN -> r.nextBoolean().toString()
        android.util.JsonToken.NUMBER, android.util.JsonToken.STRING -> r.nextString()
        else -> {
            r.skipValue()
            ""
        }
    }

    // -----------------------------------------------------------------------
    // Internal parsing helpers
    // -----------------------------------------------------------------------

    private fun parseCategories(arr: List<JSONObject>): List<StalkerCategory> {
        val out = ArrayList<StalkerCategory>(arr.size)
        for (obj in arr) {
            val id = obj.str("id")
            if (id.isBlank() || id == "*") continue
            val name = obj.str("title").ifBlank { obj.str("name") }.ifBlank { "Category $id" }
            val censored = isTruthy(obj.opt("censored"))
            out.add(StalkerCategory(id = id, name = name, censored = censored))
        }
        return out
    }

    private fun parseEnvelope(raw: String): JSONObject {
        val cleaned = stripBom(raw)
        if (cleaned.startsWith("[")) {
            return JSONObject().put("js", JSONArray(cleaned))
        }
        if (!cleaned.startsWith("{")) {
            throw StalkerException("Invalid Stalker JSON response")
        }
        return try {
            JSONObject(cleaned)
        } catch (_: Exception) {
            throw StalkerException("Invalid Stalker JSON response")
        }
    }

    private fun extractHandshake(raw: String): Pair<String, String> {
        val env = parseEnvelope(raw)
        val js = env.optJSONObject("js") ?: return "" to ""
        return js.str("token") to js.str("random")
    }

    private data class ListPayload(val first: List<JSONObject>, val totalItems: Int, val maxPageItems: Int)

    private fun extractListPayload(env: JSONObject): ListPayload {
        val jsAny = env.opt("js") ?: return ListPayload(emptyList(), 0, 0)
        return when (jsAny) {
            is JSONArray -> ListPayload(jsonArrayToObjects(jsAny), jsAny.length(), 0)
            is JSONObject -> {
                val total = jsAny.long("total_items", 0L).toInt()
                val maxPerPage = jsAny.long("max_page_items", 0L).toInt()
                val dataAny = jsAny.opt("data")
                val list = when (dataAny) {
                    is JSONArray -> jsonArrayToObjects(dataAny)
                    is JSONObject -> jsonObjectValuesToObjects(dataAny)
                    else -> {
                        // Some Stalker/Ministra builds return associative PHP arrays directly under `js`
                        // (`{"js":{"0":{"id":"10",...},"1":{"id":"11",...}}}`) with no `data` wrapper.
                        if (!jsAny.has("data")) jsonObjectValuesToObjects(jsAny) else emptyList()
                    }
                }
                ListPayload(list, total, maxPerPage)
            }
            else -> ListPayload(emptyList(), 0, 0)
        }
    }

    private fun extractArray(env: JSONObject): List<JSONObject> = extractListPayload(env).first

    private fun jsonArrayToObjects(arr: JSONArray): List<JSONObject> {
        val out = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
            if (obj != null) out.add(obj)
        }
        return out
    }

    private fun jsonObjectValuesToObjects(obj: JSONObject): List<JSONObject> {
        val keys = obj.keys().asSequence().toList()
        val sortedKeys = if (keys.all { it.toIntOrNull() != null }) keys.sortedBy { it.toInt() } else keys
        val out = ArrayList<JSONObject>(sortedKeys.size)
        for (k in sortedKeys) {
            val item = obj.optJSONObject(k)
            if (item != null) out.add(item)
        }
        return out
    }

    private fun itemSignature(obj: JSONObject): String =
        obj.str("id").ifBlank { obj.str("ch_id") }.ifBlank { obj.str("name") } + "|" + obj.str("cmd")

    private fun parseExpiryEpochSeconds(raw: String): Long {
        val s = raw.trim()
        if (s.isEmpty() || s.equals("unlimited", ignoreCase = true) || s.equals("null", ignoreCase = true)) return 0L
        s.toLongOrNull()?.let { n ->
            if (n > 1_000_000_000_000L) return n / 1000L
            if (n > 1_000_000_000L) return n
        }
        val patterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd",
            "MMMM d, yyyy, h:mm a",
            "MMMM d, yyyy",
            "dd.MM.yyyy HH:mm",
            "dd.MM.yyyy"
        )
        for (pat in patterns) {
            val fmt = SimpleDateFormat(pat, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
                isLenient = true
            }
            val parsed = runCatching { fmt.parse(s) }.getOrNull()
            if (parsed != null) return parsed.time / 1000L
        }
        return 0L
    }

    private fun parseEpgTimestampMs(raw: String): Long {
        val s = raw.trim()
        if (s.isEmpty()) return 0L
        s.toLongOrNull()?.let { n ->
            return if (n > 1_000_000_000_000L) n else n * 1000L
        }
        for (pat in listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm")) {
            val fmt = SimpleDateFormat(pat, Locale.US).apply {
                timeZone = TimeZone.getTimeZone(timezone.ifBlank { "UTC" })
            }
            val parsed = runCatching { fmt.parse(s) }.getOrNull()
            if (parsed != null) return parsed.time
        }
        return 0L
    }

    private fun JSONObject.str(name: String, def: String = ""): String {
        if (!has(name) || isNull(name)) return def
        val v = opt(name) ?: return def
        val s = v.toString()
        return if (s == "null") def else s
    }

    private fun JSONObject.long(name: String, def: Long = 0L): Long {
        if (!has(name) || isNull(name)) return def
        return when (val v = opt(name)) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: def
            else -> def
        }
    }

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

        val STB_MODELS: List<StbModelSpec> = listOf(
            StbModelSpec(
                model = "MAG250",
                userAgent = DEFAULT_USER_AGENT,
                imageVersion = "218",
                hwVersion = "1.7-BD-00",
                verDescription = "ImageDescription: 0.2.18-r23-250; ImageDate: Thu Jan 1 00:00:00 UTC 2026; PORTAL version: 5.6.0; API Version: JS API version: 331; STB API version: 146; Player Engine version: 0x58c"
            ),
            StbModelSpec(
                model = "MAG254",
                userAgent = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG254 stbapp ver: 2 rev: 250 Safari/533.3",
                imageVersion = "218",
                hwVersion = "1.7-BD-00",
                verDescription = "ImageDescription: 0.2.18-r23-254; ImageDate: Thu Jan 1 00:00:00 UTC 2026; PORTAL version: 5.6.0; API Version: JS API version: 331; STB API version: 146; Player Engine version: 0x58c"
            ),
            StbModelSpec(
                model = "MAG322",
                userAgent = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG322 stbapp ver: 2 rev: 250 Safari/533.3",
                imageVersion = "220",
                hwVersion = "2.12-BD-00",
                verDescription = "ImageDescription: 2.20.06-322; ImageDate: Thu Jan 1 00:00:00 UTC 2026; PORTAL version: 5.6.0; API Version: JS API version: 343; STB API version: 146; Player Engine version: 0x58c"
            ),
            StbModelSpec(
                model = "MAG424",
                userAgent = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG424 stbapp ver: 2 rev: 250 Safari/533.3",
                imageVersion = "220",
                hwVersion = "2.14-BD-00",
                verDescription = "ImageDescription: 2.20.08-424; ImageDate: Thu Jan 1 00:00:00 UTC 2026; PORTAL version: 5.6.0; API Version: JS API version: 343; STB API version: 146; Player Engine version: 0x58c"
            ),
            StbModelSpec(
                model = "MAG524",
                userAgent = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG524 stbapp ver: 2 rev: 250 Safari/533.3",
                imageVersion = "220",
                hwVersion = "2.15-BD-00",
                verDescription = "ImageDescription: 2.20.10-524; ImageDate: Thu Jan 1 00:00:00 UTC 2026; PORTAL version: 5.6.0; API Version: JS API version: 343; STB API version: 146; Player Engine version: 0x58c"
            )
        )

        val STB_MODEL_NAMES: List<String> = STB_MODELS.map { it.model }

        fun modelSpecFor(model: String): StbModelSpec =
            STB_MODELS.firstOrNull { it.model.equals(model.trim(), ignoreCase = true) } ?: STB_MODELS.first()

        val FALLBACK_USER_AGENTS = listOf(
            DEFAULT_USER_AGENT,
            "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG250 stbapp ver: 2 rev: 250 Safari/533.3",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        )

        private const val EP_PREFIX = "stalker_ep:"
        private val CMD_PREFIXES = Regex("^(?:ffmpeg|ffrt[0-9]*|auto|rtsp|rtp|http_proxy|pipe)\\s+", RegexOption.IGNORE_CASE)

        private fun hashHex(algo: String, input: String): String {
            val md = MessageDigest.getInstance(algo)
            val bytes = md.digest(input.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            return sb.toString()
        }

        private fun md5Hex(input: String): String = hashHex("MD5", input)
        private fun sha1Hex(input: String): String = hashHex("SHA-1", input)
        private fun sha256Hex(input: String): String = hashHex("SHA-256", input)
        private val SEASON_RE = Regex("(?:season|\\bs)\\s*0*(\\d+)", RegexOption.IGNORE_CASE)
        private val EPISODE_RE = Regex("(?:episode|\\bep?\\b)\\s*0*(\\d+)", RegexOption.IGNORE_CASE)
        private val TRAILING_NUM_RE = Regex("(\\d+)\\s*$")

        private fun stripBom(s: String): String =
            s.trimStart('\uFEFF', ' ', '\t', '\r', '\n')

        private fun enc(s: String): String =
            URLEncoder.encode(s, StandardCharsets.UTF_8.name())

        private fun isTruthy(v: Any?): Boolean = when (v) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> v == "1" || v.equals("true", ignoreCase = true)
            else -> false
        }

        private val NOT_VALID_RE = Regex("\"not_valid\"\\s*:\\s*\"?1\"?(?:\\s*[,}])")
        private val EMPTY_STREAM_PARAM_RE = Regex("[?&]stream=(?:&|$)")

        fun isBrokenPlayLink(url: String): Boolean = EMPTY_STREAM_PARAM_RE.containsMatchIn(url)

        private fun isAuthFailure(raw: String): Boolean {
            if (raw.isEmpty()) return true
            val low = raw.lowercase(Locale.ROOT)
            return low.contains("authorization failed") ||
                low.contains("access denied") ||
                NOT_VALID_RE.containsMatchIn(low)
        }

        /** Normalizes any user-entered MAC address to `00:1A:79:XX:XX:XX`, or returns null if invalid. */
        fun normalizeMac(raw: String): String? {
            val hex = raw.trim().replace(Regex("[:\\-\\s.]"), "").uppercase(Locale.ROOT)
            if (hex.length != 12 || !hex.all { it in '0'..'9' || it in 'A'..'F' }) return null
            return hex.chunked(2).joinToString(":")
        }

        fun normalizePortalUrl(raw: String): String {
            var s = raw.trim()
            if (s.isEmpty()) return ""
            if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
                s = "http://$s"
            }
            return s.trimEnd('/')
        }

        fun endpointCandidates(raw: String): List<String> {
            val base = normalizePortalUrl(raw)
            if (base.isEmpty()) return emptyList()
            if (base.substringBefore('?').lowercase(Locale.ROOT).endsWith(".php")) {
                return listOf(base.substringBefore('?'))
            }
            val root = base
                .removeSuffix("/c")
                .removeSuffix("/stalker_portal/c")
                .removeSuffix("/stalker_portal")
                .trimEnd('/')
            val list = ArrayList<String>(6)
            if (base.endsWith("/c")) list.add("$base/server/load.php")
            list.add("$base/portal.php")
            list.add("$base/server/load.php")
            if (root != base) {
                list.add("$root/portal.php")
                list.add("$root/server/load.php")
            }
            list.add("$root/c/server/load.php")
            list.add("$root/stalker_portal/server/load.php")
            list.add("$root/stalker_portal/c/server/load.php")
            return list.distinct()
        }

        /** Strips Stalker playback command prefixes (`ffmpeg `, `ffrt `, `ffrt2 `, `auto `, etc.) and trailing flags. */
        fun cleanCmd(raw: String): String {
            var s = raw.trim()
            while (true) {
                val next = CMD_PREFIXES.replaceFirst(s, "").trim()
                if (next == s) break
                s = next
            }
            if (s.startsWith("http://", ignoreCase = true) ||
                s.startsWith("https://", ignoreCase = true) ||
                s.startsWith("rtsp://", ignoreCase = true) ||
                s.startsWith("rtp://", ignoreCase = true) ||
                s.startsWith("rtmp://", ignoreCase = true)
            ) {
                s = s.substringBefore(' ').trim()
            }
            return s
        }

        fun resolveMediaUrl(endpoint: String, raw: String): String {
            val s = raw.trim()
            if (s.isEmpty()) return ""
            if (s.startsWith("http://", ignoreCase = true) ||
                s.startsWith("https://", ignoreCase = true) ||
                s.startsWith("rtsp://", ignoreCase = true) ||
                s.startsWith("rtmp://", ignoreCase = true) ||
                s.startsWith("rtp://", ignoreCase = true) ||
                s.startsWith("udp://", ignoreCase = true) ||
                s.startsWith("igmp://", ignoreCase = true)
            ) return s
            val ep = endpoint.toHttpUrlOrNull() ?: return s
            if (s.startsWith("//")) return "${ep.scheme}:$s"
            val origin = "${ep.scheme}://${ep.host}${if (ep.port != 80 && ep.port != 443) ":${ep.port}" else ""}"
            return if (s.startsWith("/")) origin + s else "$origin/$s"
        }

        fun isDirectlyPlayableUrl(url: String): Boolean {
            if (url.isBlank()) return false
            val low = url.lowercase(Locale.ROOT)
            if (!low.startsWith("http://") && !low.startsWith("https://") && !low.startsWith("rtsp://") && !low.startsWith("rtp://") && !low.startsWith("udp://")) return false
            // Stalker live channels often store placeholder `http://localhost/ch/123` strictly as input to create_link.
            val host = runCatching { java.net.URI(url).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return false
            return host != "localhost" && host != "127.0.0.1" && host != "0.0.0.0"
        }

        fun encodeEpisodeCmd(desc: StalkerEpisodeDescriptor): String {
            val payload = JSONObject().apply {
                put("t", desc.type)
                put("v", desc.videoId)
                put("s", desc.seasonId)
                put("e", desc.episodeId)
                put("n", desc.seriesNumber)
                put("c", desc.parentCmd)
            }.toString()
            return EP_PREFIX + payload
        }

        fun decodeEpisodeCmd(raw: String): StalkerEpisodeDescriptor? {
            if (!raw.startsWith(EP_PREFIX)) return null
            return try {
                val obj = JSONObject(raw.removePrefix(EP_PREFIX))
                StalkerEpisodeDescriptor(
                    type = obj.optString("t", "series"),
                    videoId = obj.optString("v", ""),
                    seasonId = obj.optString("s", "0"),
                    episodeId = obj.optString("e", ""),
                    seriesNumber = obj.optInt("n", 1),
                    parentCmd = obj.optString("c", "")
                )
            } catch (_: Exception) {
                null
            }
        }

        private fun hasNonEmptySeriesArray(obj: JSONObject): Boolean {
            val arr = obj.optJSONArray("series") ?: return false
            return arr.length() > 0
        }

        private fun inferExtension(raw: String): String {
            val path = cleanCmd(raw).substringBefore('?').substringBefore('#')
            val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return if (ext in setOf("mp4", "mkv", "avi", "ts", "m3u8", "mpd", "mpg", "mov")) ext else "mp4"
        }

        private fun extractSeasonFromTitle(name: String): Int? =
            SEASON_RE.find(name)?.groupValues?.getOrNull(1)?.toIntOrNull()

        private fun extractEpisodeFromTitle(name: String): Int? =
            EPISODE_RE.find(name)?.groupValues?.getOrNull(1)?.toIntOrNull()

        private fun extractTrailingNumber(name: String): Int? =
            TRAILING_NUM_RE.find(name)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }
}
