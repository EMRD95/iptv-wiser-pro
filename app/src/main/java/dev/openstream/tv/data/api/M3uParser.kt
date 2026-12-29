package dev.openstream.tv.data.api

import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InputStreamReader

/** One entry parsed from an M3U / M3U8 playlist. */
data class M3uEntry(
    val name: String,
    val url: String,
    val logo: String = "",
    val group: String = "",
    val tvgId: String = "",
    val duration: Int = -1,
    val kind: String = "live", // live | movie | series
    val containerExtension: String = "",
    val userAgent: String = "",
    val referer: String = "",
    val drmType: String = "",
    val drmKey: String = "",
    val manifestType: String = ""
)

data class M3uResult(
    val entries: List<M3uEntry>,
    val epgUrl: String = ""
)

/**
 * Tolerant M3U parser. Handles #EXTINF attributes (tvg-id, tvg-logo, group-title),
 * #EXTGRP, #EXTVLCOPT (http-user-agent / http-referrer), #KODIPROP and BOM/CRLF.
 */
object M3uParser {

    private val ATTR_REGEX = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")
    private val X_TVG_URL_REGEX = Regex("x-tvg-url=\"([^\"]*)\"")
    private val URL_TVG_REGEX = Regex("url-tvg=\"([^\"]*)\"")

    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "avi", "mov", "webm", "m4v", "mpg", "mpeg", "wmv", "flv", "3gp", "ogv", "divx"
    )

    private val SERIES_REGEX = Regex("^(.*?)[\\s._-]*[Ss](\\d{1,2})[\\s._-]*[Ee](\\d{1,3})(.*)$")

    fun parse(text: String): M3uResult {
        val entries = ArrayList<M3uEntry>()
        val epgUrl = parseStream(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))) { entries.add(it) }
        return M3uResult(entries, epgUrl)
    }

    /**
     * Streams an M3U/M3U8 playlist line by line without loading the whole file or entry list into RAM.
     * Caller owns [input]. Returns the `x-tvg-url` / `url-tvg` header attribute if present.
     */
    fun parseStream(input: InputStream, onEntry: (M3uEntry) -> Unit): String {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 64 * 1024)
        var epgUrl = ""

        var pendingDuration = -1
        var pendingAttrs: Map<String, String> = emptyMap()
        var pendingName = ""
        var pendingGroup = ""
        var pendingUa = ""
        var pendingReferer = ""
        var pendingDrmType = ""
        var pendingDrmKey = ""
        var pendingManifestType = ""
        var hasExtInf = false

        while (true) {
            val rawLine = reader.readLine() ?: break
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue

            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    epgUrl = X_TVG_URL_REGEX.find(line)?.groupValues?.get(1)
                        ?.ifBlank { null }
                        ?: URL_TVG_REGEX.find(line)?.groupValues?.get(1)
                        ?: ""
                    pendingAttrs = emptyMap()
                }

                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    hasExtInf = true
                    pendingAttrs = parseAttrs(line)
                    val commaIdx = nameStartIndex(line)
                    pendingName = if (commaIdx >= 0) line.substring(commaIdx + 1).trim() else ""
                    pendingDuration = line.removePrefix("#EXTINF:")
                        .substringBefore(' ')
                        .substringBefore(',')
                        .toIntOrNull() ?: -1
                    pendingGroup = pendingAttrs["group-title"] ?: ""
                    pendingUa = ""
                    pendingReferer = ""
                    pendingDrmType = ""
                    pendingDrmKey = ""
                    pendingManifestType = ""
                }

                line.startsWith("#EXTGRP", ignoreCase = true) -> {
                    val g = line.substringAfter(':').trim()
                    if (g.isNotEmpty()) pendingGroup = g
                }

                line.startsWith("#EXTVLCOPT", ignoreCase = true) -> {
                    val opt = line.substringAfter(':').trim()
                    when {
                        opt.startsWith("http-user-agent=", true) -> pendingUa = opt.substringAfter('=').trim()
                        opt.startsWith("http-referrer=", true) || opt.startsWith("http-referer=", true) ->
                            pendingReferer = opt.substringAfter('=').trim()
                    }
                }

                line.startsWith("#KODIPROP", ignoreCase = true) -> {
                    val prop = line.substringAfter(':').trim()
                    val key = prop.substringBefore('=').trim().lowercase()
                    val value = prop.substringAfter('=', "").trim()
                    when (key) {
                        "inputstream.adaptive.license_type" -> pendingDrmType = value
                        "inputstream.adaptive.license_key" -> pendingDrmKey = value
                        "inputstream.adaptive.manifest_type" -> pendingManifestType = value.lowercase()
                        "inputstream.adaptive.stream_headers" -> {
                            for (part in value.split('&')) {
                                val hk = part.substringBefore('=').trim().lowercase()
                                val hv = part.substringAfter('=', "").trim()
                                if (hv.isEmpty()) continue
                                if (hk == "user-agent" && pendingUa.isBlank()) pendingUa = hv
                                if ((hk == "referer" || hk == "referrer") && pendingReferer.isBlank()) pendingReferer = hv
                            }
                        }
                    }
                }

                line.startsWith("#") -> {
                    // Unknown directive, ignore.
                }

                else -> {
                    // A URL line.
                    if (!hasExtInf) {
                        // Bare URL list without #EXTINF: still useful.
                        onEntry(buildEntry(url = line, name = "", attrs = emptyMap(), group = "", duration = -1, ua = "", ref = ""))
                    } else {
                        onEntry(
                            buildEntry(
                                line, pendingName, pendingAttrs, pendingGroup, pendingDuration,
                                pendingUa, pendingReferer, pendingDrmType, pendingDrmKey, pendingManifestType
                            )
                        )
                    }
                    hasExtInf = false
                    pendingName = ""
                    pendingGroup = ""
                    pendingUa = ""
                    pendingReferer = ""
                    pendingDrmType = ""
                    pendingDrmKey = ""
                    pendingManifestType = ""
                    pendingAttrs = emptyMap()
                    pendingDuration = -1
                }
            }
        }
        return epgUrl
    }

    private fun buildEntry(
        url: String,
        name: String,
        attrs: Map<String, String>,
        group: String,
        duration: Int,
        ua: String,
        ref: String,
        drmType: String = "",
        drmKey: String = "",
        manifestType: String = ""
    ): M3uEntry {
        val cleanUrl = url.substringBefore('|').trim() // strip Kodi "|User-Agent=..." suffix
        val path = cleanUrl.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('.', "").lowercase()
        val lowerPath = path.lowercase()

        var kind = "live"
        var container = ""

        val isSeriesPath = lowerPath.contains("/series/")
        val seriesMatch = SERIES_REGEX.matchEntire(name.trim())

        if (isSeriesPath || (seriesMatch != null && ext in VIDEO_EXTENSIONS)) {
            kind = "series"
            container = ext
        } else if (lowerPath.contains("/movie/") || ext in VIDEO_EXTENSIONS) {
            kind = "movie"
            container = ext.ifBlank { "mp4" }
        }

        val displayName = name.ifBlank { path.substringAfterLast('/').substringBeforeLast('.') }
        return M3uEntry(
            name = displayName,
            url = cleanUrl,
            logo = attrs["tvg-logo"] ?: attrs["logo"] ?: "",
            group = group.ifBlank { attrs["group-title"] ?: "" }.ifBlank { "Uncategorized" },
            tvgId = attrs["tvg-id"] ?: "",
            duration = duration,
            kind = kind,
            containerExtension = container,
            userAgent = ua,
            referer = ref,
            drmType = drmType,
            drmKey = drmKey,
            manifestType = manifestType
        )
    }

    /** Returns the index of the comma separating attributes from the display name. */
    private fun nameStartIndex(line: String): Int {
        var inQuotes = false
        var lastQuote = -1
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') {
                inQuotes = !inQuotes
                lastQuote = i
            } else if (c == ',' && !inQuotes) {
                return i
            }
        }
        // No comma outside quotes: fall back to comma after the last quote, else any comma.
        val afterQuote = if (lastQuote >= 0) line.indexOf(',', lastQuote) else -1
        return if (afterQuote >= 0) afterQuote else line.lastIndexOf(',')
    }

    private fun parseAttrs(line: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (m in ATTR_REGEX.findAll(line)) {
            map[m.groupValues[1].lowercase()] = m.groupValues[2]
        }
        return map
    }

    /** Splits a "Show S01E02" style title into (series, season, episode). Returns null when not matched. */
    fun parseSeriesEpisode(name: String): Triple<String, Int, Int>? {
        val m = SERIES_REGEX.matchEntire(name.trim()) ?: return null
        val title = m.groupValues[1].trim().trimEnd('-', '_', '.', ' ').ifBlank { "Series" }
        return Triple(title, m.groupValues[2].toIntOrNull() ?: 1, m.groupValues[3].toIntOrNull() ?: 1)
    }
}
