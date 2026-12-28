package dev.openstream.tv.data.api

import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Zero-allocation UTF-8 streaming JSON array scanner for large Xtream payloads
 * (`get_live_streams`, `get_vod_streams`, `get_series`).
 *
 * Avoids `android.util.JsonReader`'s per-key and per-token String allocations while preserving
 * RFC 8259 string unescaping (including `\uXXXX` and UTF-16 surrogate pairs), multi-byte UTF-8,
 * optional UTF-8 BOM, nested unknown values, and numeric/boolean/null scalars.
 */
object XtreamJsonScanner {

    private const val READ_BUF_SIZE = 131_072
    private const val MAX_SCRATCH_SIZE = 2 * 1024 * 1024

    fun scanLiveArray(
        file: File,
        onItem: (
            streamId: String,
            name: String,
            icon: String,
            epgChannelId: String,
            categoryId: String,
            num: Int,
            tvArchive: Boolean,
            tvArchiveDuration: Int,
            added: String,
            isAdult: Boolean
        ) -> Unit
    ): Int = FileInputStream(file).use { scanLiveArray(it, onItem) }

    fun scanLiveArray(
        input: InputStream,
        onItem: (
            streamId: String,
            name: String,
            icon: String,
            epgChannelId: String,
            categoryId: String,
            num: Int,
            tvArchive: Boolean,
            tvArchiveDuration: Int,
            added: String,
            isAdult: Boolean
        ) -> Unit
    ): Int {
        val c = Cursor(input)
        c.skipBom()
        if (c.skipWs() != '['.code) return 0
        c.advance()
        var count = 0
        while (true) {
            val ch = c.skipWs()
            if (ch == -1 || ch == ']'.code) break
            if (ch == ','.code) {
                c.advance()
                continue
            }
            if (ch != '{'.code) {
                c.skipValue()
                continue
            }
            c.advance()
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
            while (true) {
                val k = c.skipWs()
                if (k == -1 || k == '}'.code) {
                    if (k == '}'.code) c.advance()
                    break
                }
                if (k == ','.code) {
                    c.advance()
                    continue
                }
                if (k != '"'.code) {
                    c.skipValue()
                    continue
                }
                c.advance()
                val key = c.readKey()
                c.skipWs()
                if (c.peek() == ':'.code) c.advance()
                if (key != null) {
                    when (key) {
                        "stream_id" -> id = c.readScalar()
                        "name" -> name = c.readScalar()
                        "stream_icon" -> icon = c.readScalar()
                        "epg_channel_id" -> epgChannelId = c.readScalar()
                        "category_id" -> categoryId = c.readScalar()
                        "num" -> num = c.readIntScalar()
                        "tv_archive" -> tvArchive = c.readFlagOne()
                        "tv_archive_duration" -> tvArchiveDuration = c.readIntScalar()
                        "added" -> added = c.readScalar()
                        "is_adult" -> isAdult = c.readFlagOne()
                        else -> c.skipValue()
                    }
                } else {
                    when {
                        c.keyEquals("stream_id") -> id = c.readScalar()
                        c.keyEquals("name") -> name = c.readScalar()
                        c.keyEquals("stream_icon") -> icon = c.readScalar()
                        c.keyEquals("epg_channel_id") -> epgChannelId = c.readScalar()
                        c.keyEquals("category_id") -> categoryId = c.readScalar()
                        c.keyEquals("num") -> num = c.readIntScalar()
                        c.keyEquals("tv_archive") -> tvArchive = c.readFlagOne()
                        c.keyEquals("tv_archive_duration") -> tvArchiveDuration = c.readIntScalar()
                        c.keyEquals("added") -> added = c.readScalar()
                        c.keyEquals("is_adult") -> isAdult = c.readFlagOne()
                        else -> c.skipValue()
                    }
                }
            }
            if (id.isNotEmpty()) {
                onItem(
                    id,
                    if (name.isEmpty()) "Channel $id" else name,
                    icon,
                    epgChannelId,
                    categoryId,
                    num,
                    tvArchive,
                    tvArchiveDuration,
                    added,
                    isAdult
                )
                count++
            }
        }
        return count
    }

    fun scanMovieArray(
        file: File,
        onItem: (
            streamId: String,
            name: String,
            icon: String,
            categoryId: String,
            ext: String,
            rating: String,
            added: String,
            tmdbId: String,
            num: Int,
            isAdult: Boolean
        ) -> Unit
    ): Int = FileInputStream(file).use { scanMovieArray(it, onItem) }

    fun scanMovieArray(
        input: InputStream,
        onItem: (
            streamId: String,
            name: String,
            icon: String,
            categoryId: String,
            ext: String,
            rating: String,
            added: String,
            tmdbId: String,
            num: Int,
            isAdult: Boolean
        ) -> Unit
    ): Int {
        val c = Cursor(input)
        c.skipBom()
        if (c.skipWs() != '['.code) return 0
        c.advance()
        var count = 0
        while (true) {
            val ch = c.skipWs()
            if (ch == -1 || ch == ']'.code) break
            if (ch == ','.code) {
                c.advance()
                continue
            }
            if (ch != '{'.code) {
                c.skipValue()
                continue
            }
            c.advance()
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
            while (true) {
                val k = c.skipWs()
                if (k == -1 || k == '}'.code) {
                    if (k == '}'.code) c.advance()
                    break
                }
                if (k == ','.code) {
                    c.advance()
                    continue
                }
                if (k != '"'.code) {
                    c.skipValue()
                    continue
                }
                c.advance()
                val key = c.readKey()
                c.skipWs()
                if (c.peek() == ':'.code) c.advance()
                if (key != null) {
                    when (key) {
                        "stream_id" -> id = c.readScalar()
                        "name" -> name = c.readScalar()
                        "stream_icon" -> icon = c.readScalar()
                        "category_id" -> categoryId = c.readScalar()
                        "container_extension" -> ext = c.readScalar().ifEmpty { "mp4" }
                        "rating" -> rating = c.readScalar()
                        "added" -> added = c.readScalar()
                        "tmdb_id" -> tmdbId = c.readScalar()
                        "num" -> num = c.readIntScalar()
                        "is_adult" -> isAdult = c.readFlagOne()
                        else -> c.skipValue()
                    }
                } else {
                    when {
                        c.keyEquals("stream_id") -> id = c.readScalar()
                        c.keyEquals("name") -> name = c.readScalar()
                        c.keyEquals("stream_icon") -> icon = c.readScalar()
                        c.keyEquals("category_id") -> categoryId = c.readScalar()
                        c.keyEquals("container_extension") -> ext = c.readScalar().ifEmpty { "mp4" }
                        c.keyEquals("rating") -> rating = c.readScalar()
                        c.keyEquals("added") -> added = c.readScalar()
                        c.keyEquals("tmdb_id") -> tmdbId = c.readScalar()
                        c.keyEquals("num") -> num = c.readIntScalar()
                        c.keyEquals("is_adult") -> isAdult = c.readFlagOne()
                        else -> c.skipValue()
                    }
                }
            }
            if (id.isNotEmpty()) {
                onItem(
                    id,
                    if (name.isEmpty()) "Movie $id" else name.trim(),
                    icon,
                    categoryId,
                    ext,
                    rating,
                    added,
                    tmdbId,
                    num,
                    isAdult
                )
                count++
            }
        }
        return count
    }

    fun scanSeriesArray(
        file: File,
        onItem: (
            seriesId: String,
            name: String,
            cover: String,
            categoryId: String,
            plot: String,
            cast: String,
            director: String,
            genre: String,
            releaseDate: String,
            lastModified: String,
            rating: String,
            backdrop: String,
            youtubeTrailer: String,
            episodeRunTime: String,
            tmdbId: String,
            num: Int,
            isAdult: Boolean
        ) -> Unit
    ): Int = FileInputStream(file).use { scanSeriesArray(it, onItem) }

    fun scanSeriesArray(
        input: InputStream,
        onItem: (
            seriesId: String,
            name: String,
            cover: String,
            categoryId: String,
            plot: String,
            cast: String,
            director: String,
            genre: String,
            releaseDate: String,
            lastModified: String,
            rating: String,
            backdrop: String,
            youtubeTrailer: String,
            episodeRunTime: String,
            tmdbId: String,
            num: Int,
            isAdult: Boolean
        ) -> Unit
    ): Int {
        val c = Cursor(input)
        c.skipBom()
        if (c.skipWs() != '['.code) return 0
        c.advance()
        var count = 0
        while (true) {
            val ch = c.skipWs()
            if (ch == -1 || ch == ']'.code) break
            if (ch == ','.code) {
                c.advance()
                continue
            }
            if (ch != '{'.code) {
                c.skipValue()
                continue
            }
            c.advance()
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
            while (true) {
                val k = c.skipWs()
                if (k == -1 || k == '}'.code) {
                    if (k == '}'.code) c.advance()
                    break
                }
                if (k == ','.code) {
                    c.advance()
                    continue
                }
                if (k != '"'.code) {
                    c.skipValue()
                    continue
                }
                c.advance()
                val key = c.readKey()
                c.skipWs()
                if (c.peek() == ':'.code) c.advance()
                if (key != null) {
                    when (key) {
                        "series_id" -> id = c.readScalar()
                        "name" -> name = c.readScalar()
                        "cover" -> cover = c.readScalar()
                        "category_id" -> categoryId = c.readScalar()
                        "plot" -> plot = c.readScalar()
                        "cast" -> cast = c.readScalar()
                        "director" -> director = c.readScalar()
                        "genre" -> genre = c.readScalar()
                        "releaseDate" -> releaseDate = c.readScalar()
                        "last_modified" -> lastModified = c.readScalar()
                        "rating" -> rating = c.readScalar()
                        "backdrop_path" -> backdrop = c.readBackdrop()
                        "youtube_trailer" -> youtubeTrailer = c.readScalar()
                        "episode_run_time" -> episodeRunTime = c.readScalar()
                        "tmdb_id" -> tmdbId = c.readScalar()
                        "num" -> num = c.readIntScalar()
                        "is_adult" -> isAdult = c.readFlagOne()
                        else -> c.skipValue()
                    }
                } else {
                    when {
                        c.keyEquals("series_id") -> id = c.readScalar()
                        c.keyEquals("name") -> name = c.readScalar()
                        c.keyEquals("cover") -> cover = c.readScalar()
                        c.keyEquals("category_id") -> categoryId = c.readScalar()
                        c.keyEquals("plot") -> plot = c.readScalar()
                        c.keyEquals("cast") -> cast = c.readScalar()
                        c.keyEquals("director") -> director = c.readScalar()
                        c.keyEquals("genre") -> genre = c.readScalar()
                        c.keyEquals("releaseDate") -> releaseDate = c.readScalar()
                        c.keyEquals("last_modified") -> lastModified = c.readScalar()
                        c.keyEquals("rating") -> rating = c.readScalar()
                        c.keyEquals("backdrop_path") -> backdrop = c.readBackdrop()
                        c.keyEquals("youtube_trailer") -> youtubeTrailer = c.readScalar()
                        c.keyEquals("episode_run_time") -> episodeRunTime = c.readScalar()
                        c.keyEquals("tmdb_id") -> tmdbId = c.readScalar()
                        c.keyEquals("num") -> num = c.readIntScalar()
                        c.keyEquals("is_adult") -> isAdult = c.readFlagOne()
                        else -> c.skipValue()
                    }
                }
            }
            if (id.isNotEmpty()) {
                onItem(
                    id,
                    if (name.isEmpty()) "Series $id" else name,
                    cover,
                    categoryId,
                    plot,
                    cast,
                    director,
                    genre,
                    releaseDate,
                    lastModified,
                    rating,
                    backdrop,
                    youtubeTrailer,
                    episodeRunTime,
                    tmdbId,
                    num,
                    isAdult
                )
                count++
            }
        }
        return count
    }

    private class Cursor(private val input: InputStream) {
        private val buf = ByteArray(READ_BUF_SIZE)
        private var pos = 0
        private var len = 0
        private var scratch = ByteArray(4096)
        private var keyLen = 0
        private var hasEscape = false
        private val escBuilder = StringBuilder(256)

        private fun refill(): Boolean {
            len = input.read(buf)
            pos = 0
            return len > 0
        }

        fun peek(): Int {
            if (pos >= len && !refill()) return -1
            return buf[pos].toInt() and 0xFF
        }

        fun nextByte(): Int {
            if (pos >= len && !refill()) return -1
            return buf[pos++].toInt() and 0xFF
        }

        fun advance() {
            pos++
        }

        fun skipBom() {
            if (peek() != 0xEF) return
            pos++
            if (peek() == 0xBB) {
                pos++
                if (peek() == 0xBF) {
                    pos++
                }
            }
        }

        fun skipWs(): Int {
            while (true) {
                val c = peek()
                if (c == -1) return -1
                if (c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code) {
                    pos++
                } else {
                    return c
                }
            }
        }

        private fun appendScratch(b: Byte, idx: Int): Int {
            if (idx >= scratch.size) {
                if (scratch.size >= MAX_SCRATCH_SIZE) return idx
                scratch = scratch.copyOf(minOf(scratch.size * 2, MAX_SCRATCH_SIZE))
            }
            scratch[idx] = b
            return idx + 1
        }

        /** Reads raw bytes inside a JSON string (opening `"` already consumed) into [scratch]. */
        private fun readRawString(): Int {
            var n = 0
            hasEscape = false
            while (true) {
                if (pos >= len && !refill()) break
                val start = pos
                var i = start
                val l = len
                var stopByte = 0
                while (i < l) {
                    val b = buf[i].toInt() and 0xFF
                    if (b == '"'.code || b == '\\'.code) {
                        stopByte = b
                        break
                    }
                    i++
                }
                val chunk = i - start
                if (chunk > 0) {
                    if (n + chunk > scratch.size && scratch.size < MAX_SCRATCH_SIZE) {
                        var newCap = scratch.size
                        while (newCap < n + chunk && newCap < MAX_SCRATCH_SIZE) newCap *= 2
                        scratch = scratch.copyOf(minOf(newCap, MAX_SCRATCH_SIZE))
                    }
                    val copyLen = minOf(chunk, scratch.size - n)
                    if (copyLen > 0) {
                        System.arraycopy(buf, start, scratch, n, copyLen)
                        n += copyLen
                    }
                    pos = i
                }
                if (stopByte == '"'.code) {
                    pos = i + 1
                    break
                } else if (stopByte == '\\'.code) {
                    hasEscape = true
                    pos = i + 1
                    n = appendScratch('\\'.code.toByte(), n)
                    val esc = nextByte()
                    if (esc == -1) break
                    n = appendScratch(esc.toByte(), n)
                } else {
                    pos = l
                }
            }
            return n
        }

        /**
         * Reads an object property name (opening `"` already consumed).
         * Returns `null` on the unescaped fast path (bytes stored in [scratch]`[0..keyLen)`)
         * so callers match with [keyEquals] with zero allocation.
         */
        fun readKey(): String? {
            keyLen = readRawString()
            return if (hasEscape) unescapeScratch(keyLen) else null
        }

        fun keyEquals(target: String): Boolean {
            val n = keyLen
            if (n != target.length) return false
            val s = scratch
            for (i in 0 until n) {
                if ((s[i].toInt() and 0xFF) != target[i].code) return false
            }
            return true
        }

        private fun readStringAfterQuote(): String {
            val n = readRawString()
            if (n == 0) return ""
            return if (!hasEscape) {
                String(scratch, 0, n, Charsets.UTF_8)
            } else {
                unescapeScratch(n)
            }
        }

        private fun skipStringAfterQuote() {
            while (true) {
                if (pos >= len && !refill()) return
                var i = pos
                val l = len
                while (i < l) {
                    val b = buf[i].toInt() and 0xFF
                    if (b == '"'.code) {
                        pos = i + 1
                        return
                    }
                    if (b == '\\'.code) {
                        pos = i + 1
                        if (nextByte() == -1) return
                        i = pos
                        continue
                    }
                    i++
                }
                pos = l
            }
        }

        private fun readTokenBytes(): Int {
            var n = 0
            while (true) {
                val c = peek()
                if (c == -1 || c == ','.code || c == '}'.code || c == ']'.code ||
                    c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code
                ) {
                    break
                }
                pos++
                n = appendScratch(c.toByte(), n)
            }
            return n
        }

        fun readScalar(): String {
            val c = skipWs()
            if (c == -1) return ""
            return when (c) {
                '"'.code -> {
                    advance()
                    readStringAfterQuote()
                }
                'n'.code -> {
                    skipValue()
                    ""
                }
                '{'.code, '['.code -> {
                    skipValue()
                    ""
                }
                else -> {
                    val n = readTokenBytes()
                    if (n == 0) "" else String(scratch, 0, n, Charsets.UTF_8)
                }
            }
        }

        fun readBackdrop(): String {
            val c = skipWs()
            if (c == -1) return ""
            return when (c) {
                '"'.code -> {
                    advance()
                    readStringAfterQuote()
                }
                '['.code -> {
                    advance()
                    val next = skipWs()
                    if (next == ']'.code || next == -1) {
                        if (next == ']'.code) advance()
                        return ""
                    }
                    val first = readScalar()
                    while (true) {
                        val t = skipWs()
                        if (t == -1) break
                        if (t == ']'.code) {
                            advance()
                            break
                        }
                        if (t == ','.code) {
                            advance()
                            continue
                        }
                        skipValue()
                    }
                    first
                }
                else -> {
                    skipValue()
                    ""
                }
            }
        }

        fun readIntScalar(): Int {
            val c = skipWs()
            if (c == -1) return 0
            if (c == '"'.code) {
                advance()
                val n = readRawString()
                return if (!hasEscape) parseIntBytes(scratch, n) else unescapeScratch(n).toIntOrNull() ?: 0
            }
            if (c == '-'.code || c in '0'.code..'9'.code) {
                val n = readTokenBytes()
                return parseIntBytes(scratch, n)
            }
            skipValue()
            return 0
        }

        fun readFlagOne(): Boolean {
            val c = skipWs()
            if (c == -1) return false
            if (c == '"'.code) {
                advance()
                val n = readRawString()
                return n == 1 && !hasEscape && scratch[0] == '1'.code.toByte()
            }
            if (c in '0'.code..'9'.code) {
                val n = readTokenBytes()
                return n == 1 && scratch[0] == '1'.code.toByte()
            }
            skipValue()
            return false
        }

        fun skipValue() {
            val c = skipWs()
            if (c == -1) return
            if (c == '"'.code) {
                advance()
                skipStringAfterQuote()
                return
            }
            if (c == '{'.code || c == '['.code) {
                var depth = 0
                while (true) {
                    val x = nextByte()
                    if (x == -1) return
                    when (x) {
                        '"'.code -> skipStringAfterQuote()
                        '{'.code, '['.code -> depth++
                        '}'.code, ']'.code -> {
                            depth--
                            if (depth == 0) return
                        }
                    }
                }
            }
            readTokenBytes()
        }

        private fun parseIntBytes(b: ByteArray, n: Int): Int {
            if (n == 0) return 0
            var i = 0
            var neg = false
            val first = b[0].toInt() and 0xFF
            if (first == '-'.code) {
                neg = true
                i = 1
                if (n == 1) return 0
            } else if (first == '+'.code) {
                i = 1
                if (n == 1) return 0
            }
            var acc = 0L
            val limit = if (neg) 2147483648L else 2147483647L
            while (i < n) {
                val d = (b[i].toInt() and 0xFF) - '0'.code
                if (d !in 0..9) return 0
                acc = acc * 10L + d
                if (acc > limit) return 0
                i++
            }
            return if (neg) (-acc).toInt() else acc.toInt()
        }

        private fun hexVal(b: Int): Int = when (b) {
            in '0'.code..'9'.code -> b - '0'.code
            in 'a'.code..'f'.code -> b - 'a'.code + 10
            in 'A'.code..'F'.code -> b - 'A'.code + 10
            else -> -1
        }

        private fun readHex4(bytes: ByteArray, off: Int, total: Int): Int {
            if (off + 4 > total) return -1
            val h0 = hexVal(bytes[off].toInt() and 0xFF)
            val h1 = hexVal(bytes[off + 1].toInt() and 0xFF)
            val h2 = hexVal(bytes[off + 2].toInt() and 0xFF)
            val h3 = hexVal(bytes[off + 3].toInt() and 0xFF)
            if (h0 < 0 || h1 < 0 || h2 < 0 || h3 < 0) return -1
            return (h0 shl 12) or (h1 shl 8) or (h2 shl 4) or h3
        }

        private fun unescapeScratch(total: Int): String {
            val b = scratch
            val sb = escBuilder
            sb.setLength(0)
            var i = 0
            var segStart = 0
            while (i < total) {
                if (b[i] == '\\'.code.toByte()) {
                    if (i > segStart) {
                        sb.append(String(b, segStart, i - segStart, Charsets.UTF_8))
                    }
                    i++
                    if (i >= total) {
                        segStart = total
                        break
                    }
                    when (val e = b[i].toInt() and 0xFF) {
                        '"'.code -> { sb.append('"'); i++ }
                        '\\'.code -> { sb.append('\\'); i++ }
                        '/'.code -> { sb.append('/'); i++ }
                        'b'.code -> { sb.append('\b'); i++ }
                        'f'.code -> { sb.append('\u000C'); i++ }
                        'n'.code -> { sb.append('\n'); i++ }
                        'r'.code -> { sb.append('\r'); i++ }
                        't'.code -> { sb.append('\t'); i++ }
                        'u'.code -> {
                            val u1 = readHex4(b, i + 1, total)
                            if (u1 >= 0) {
                                i += 5
                                val c1 = u1.toChar()
                                if (c1.isHighSurrogate() && i + 5 < total &&
                                    b[i] == '\\'.code.toByte() && b[i + 1] == 'u'.code.toByte()
                                ) {
                                    val u2 = readHex4(b, i + 2, total)
                                    if (u2 >= 0 && u2.toChar().isLowSurrogate()) {
                                        sb.append(c1)
                                        sb.append(u2.toChar())
                                        i += 6
                                    } else {
                                        sb.append(c1)
                                    }
                                } else {
                                    sb.append(c1)
                                }
                            } else {
                                sb.append("\\u")
                                i++
                            }
                        }
                        else -> {
                            sb.append(e.toChar())
                            i++
                        }
                    }
                    segStart = i
                } else {
                    i++
                }
            }
            if (segStart < total) {
                sb.append(String(b, segStart, total - segStart, Charsets.UTF_8))
            }
            return sb.toString()
        }
    }
}
