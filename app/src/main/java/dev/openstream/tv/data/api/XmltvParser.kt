package dev.openstream.tv.data.api

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.SAXParserFactory

/** One XMLTV programme. */
data class XmltvProgramme(
    val channelId: String,
    val title: String,
    val desc: String,
    val startUtc: Long,
    val endUtc: Long
)

/**
 * Streaming XMLTV parser built on SAX (available both on Android and on the
 * desktop JVM, which keeps it unit-testable).
 */
object XmltvParser {

    /**
     * @param filterChannels only keep programmes for these channel ids (case sensitive). Empty = keep all.
     * @param fromUtc keep programmes ending after this instant.
     * @param toUtc keep programmes starting before this instant.
     * @param onProgramme invoked for each kept programme.
     * @return number of programmes delivered.
     */
    fun parse(
        stream: InputStream,
        filterChannels: Set<String> = emptySet(),
        fromUtc: Long = Long.MIN_VALUE,
        toUtc: Long = Long.MAX_VALUE,
        onProgramme: (XmltvProgramme) -> Unit
    ): Int {
        val handler = Handler(filterChannels, fromUtc, toUtc, onProgramme)
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newSAXParser()
        val source = InputSource(stream)
        source.encoding = "UTF-8"
        parser.parse(source, handler)
        return handler.count
    }

    fun parseString(
        xml: String,
        filterChannels: Set<String> = emptySet(),
        fromUtc: Long = Long.MIN_VALUE,
        toUtc: Long = Long.MAX_VALUE,
        onProgramme: (XmltvProgramme) -> Unit
    ): Int {
        val handler = Handler(filterChannels, fromUtc, toUtc, onProgramme)
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = false
        factory.newSAXParser().parse(InputSource(StringReader(xml)), handler)
        return handler.count
    }

    private class Handler(
        private val filter: Set<String>,
        private val fromUtc: Long,
        private val toUtc: Long,
        private val sink: (XmltvProgramme) -> Unit
    ) : DefaultHandler() {
        var count = 0

        private var channelId: String? = null
        private var startUtc: Long = 0
        private var endUtc: Long = 0
        private var building = false
        private var title = StringBuilder()
        private var desc = StringBuilder()
        private val text = StringBuilder()
        private var inTitle = false
        private var inDesc = false

        /** Namespace-unaware parsers report localName as "" and put the name in qName. */
        private fun tagName(localName: String?, qName: String?): String =
            (if (!qName.isNullOrEmpty()) qName else localName ?: "").lowercase()

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val name = tagName(localName, qName)
            when (name) {
                "programme" -> {
                    val ch = attributes?.getValue("channel") ?: ""
                    val start = attributes?.getValue("start") ?: ""
                    val stop = attributes?.getValue("stop") ?: ""
                    val s = parseXmltvDate(start)
                    var e = parseXmltvDate(stop)
                    if (e <= s) e = s + 60 * 60 * 1000L
                    val keep = ch.isNotEmpty() && s > 0 &&
                        (filter.isEmpty() || filter.contains(ch)) &&
                        e > fromUtc && s < toUtc
                    if (keep) {
                        building = true
                        channelId = ch
                        startUtc = s
                        endUtc = e
                        title = StringBuilder()
                        desc = StringBuilder()
                    } else {
                        building = false
                    }
                }
                "title" -> if (building) {
                    inTitle = true
                    text.setLength(0)
                }
                "desc" -> if (building) {
                    inDesc = true
                    text.setLength(0)
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inTitle || inDesc) text.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = tagName(localName, qName)
            when (name) {
                "title" -> if (inTitle) {
                    title.append(text.toString().trim())
                    inTitle = false
                }
                "desc" -> if (inDesc) {
                    desc.append(text.toString().trim())
                    inDesc = false
                }
                "programme" -> {
                    if (building) {
                        val ch = channelId
                        if (ch != null) {
                            sink(XmltvProgramme(ch, title.toString().trim(), desc.toString().trim(), startUtc, endUtc))
                            count++
                        }
                    }
                    building = false
                    channelId = null
                }
            }
        }
    }

    /**
     * Parses XMLTV dates such as:
     *  "20240101120000 +0000", "20240101120000 +0200", "20240101120000",
     *  "2024-01-01 12:00:00", "2024-01-01T12:00:00Z", "20240101120000 +01:00"
     */
    fun parseXmltvDate(value: String): Long {
        val raw = value.trim()
        if (raw.isEmpty()) return 0L

        // Split payload and timezone offset.
        var payload = raw
        var offsetMinutes = 0
        val spaceIdx = raw.lastIndexOf(' ')
        if (spaceIdx > 0) {
            val tzPart = raw.substring(spaceIdx + 1).trim()
            val parsed = parseOffsetMinutes(tzPart)
            if (parsed != null) {
                payload = raw.substring(0, spaceIdx).trim()
                offsetMinutes = parsed
            }
        }
        if (offsetMinutes == 0 && (payload.endsWith("Z") || payload.endsWith("z"))) {
            payload = payload.dropLast(1)
        }
        val tzInline = Regex("([+-]\\d{2}:?\\d{2})$").find(payload)
        if (tzInline != null) {
            parseOffsetMinutes(tzInline.groupValues[1])?.let {
                offsetMinutes = it
                payload = payload.substring(0, tzInline.range.first)
            }
        }

        val digits = payload.replace("-", "").replace(":", "").replace("T", "").replace(" ", "")
        if (digits.length < 8 || !digits.all { it.isDigit() }) return 0L

        val year = digits.substring(0, 4).toIntOrNull() ?: return 0L
        val month = digits.substring(4, 6).toIntOrNull() ?: return 0L
        val day = digits.substring(6, 8).toIntOrNull() ?: return 0L
        val hour = digits.substring(8, 10).toIntOrNull() ?: 0
        val minute = if (digits.length >= 12) digits.substring(10, 12).toIntOrNull() ?: 0 else 0
        val second = if (digits.length >= 14) digits.substring(12, 14).toIntOrNull() ?: 0 else 0

        val cal = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        cal.clear()
        cal.set(year, month - 1, day, hour, minute, second)
        val utcMillis = cal.timeInMillis
        return utcMillis - offsetMinutes * 60_000L
    }

    private fun parseOffsetMinutes(tz: String): Int? {
        val t = tz.trim()
        if (t.length < 3) return null
        val sign = when (t[0]) {
            '+' -> 1
            '-' -> -1
            else -> return null
        }
        val body = t.substring(1).replace(":", "")
        if (body.length < 2 || !body.all { it.isDigit() }) return null
        val hours = body.substring(0, 2).toIntOrNull() ?: return null
        val minutes = if (body.length >= 4) body.substring(2, 4).toIntOrNull() ?: 0 else 0
        return sign * (hours * 60 + minutes)
    }

    /** Formats a UTC millis value as a short local clock string, helper for UI code. */
    fun formatClock(utcMs: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val sdf = SimpleDateFormat("HH:mm", Locale.US)
        sdf.timeZone = tz
        return sdf.format(java.util.Date(utcMs))
    }
}
