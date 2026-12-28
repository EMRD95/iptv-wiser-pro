package dev.openstream.tv

import dev.openstream.tv.data.api.XmltvParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XmltvParserTest {

    private val sample = """
        <?xml version="1.0" encoding="UTF-8"?>
        <tv generator-info-name="test">
          <channel id="c1"><display-name>Channel One</display-name></channel>
          <channel id="c2"><display-name>Channel Two</display-name></channel>
          <programme start="20240101120000 +0000" stop="20240101130000 +0000" channel="c1">
            <title lang="en">Noon News</title>
            <desc lang="en">The latest headlines.</desc>
            <category>News</category>
          </programme>
          <programme start="20240101130000 +0000" stop="20240101140000 +0000" channel="c1">
            <title>Talk Show</title>
            <desc>Guests &amp; music.</desc>
          </programme>
          <programme start="20240101120000 +0000" stop="20240101123000 +0000" channel="c2">
            <title>Cartoons</title>
          </programme>
        </tv>
    """.trimIndent()

    @Test
    fun parsesAllProgrammes() {
        val out = ArrayList<dev.openstream.tv.data.api.XmltvProgramme>()
        val count = XmltvParser.parseString(sample) { out.add(it) }
        assertEquals(3, count)
        assertEquals("Noon News", out[0].title)
        assertEquals("The latest headlines.", out[0].desc)
        assertEquals("c1", out[0].channelId)
        assertEquals(1704110400000L, out[0].startUtc) // 2024-01-01 12:00 UTC
        assertEquals(1704114000000L, out[0].endUtc)
        assertEquals("Guests & music.", out[1].desc)
        assertEquals("Cartoons", out[2].title)
    }

    @Test
    fun filtersByChannel() {
        val out = ArrayList<String>()
        XmltvParser.parseString(sample, filterChannels = setOf("c2")) { out.add(it.title) }
        assertEquals(listOf("Cartoons"), out)
    }

    @Test
    fun filtersByTimeWindow() {
        val out = ArrayList<String>()
        // window starting at 13:00 UTC should drop the 12:00 programmes
        val from = 1704114000000L
        XmltvParser.parseString(sample, fromUtc = from, toUtc = from + 3600_000L) { out.add(it.title) }
        assertEquals(listOf("Talk Show"), out)
    }

    @Test
    fun parsesXmltvDates() {
        assertEquals(1704110400000L, XmltvParser.parseXmltvDate("20240101120000 +0000"))
        assertEquals(1704110400000L, XmltvParser.parseXmltvDate("20240101120000"))
        assertEquals(1704103200000L, XmltvParser.parseXmltvDate("20240101120000 +0200"))
        assertEquals(1704114000000L, XmltvParser.parseXmltvDate("20240101130000 +0000"))
        assertEquals(1704110400000L, XmltvParser.parseXmltvDate("2024-01-01T12:00:00Z"))
        assertEquals(1704110400000L, XmltvParser.parseXmltvDate("2024-01-01 12:00:00"))
        assertEquals(0L, XmltvParser.parseXmltvDate(""))
        assertEquals(0L, XmltvParser.parseXmltvDate("garbage"))
    }

    @Test
    fun handlesTimezoneColonSyntax() {
        assertEquals(1704103200000L, XmltvParser.parseXmltvDate("20240101120000 +02:00"))
    }

    @Test
    fun missingStopFallsBackToOneHour() {
        val xml = """<tv><programme start="20240101120000 +0000" channel="c"><title>X</title></programme></tv>"""
        val out = ArrayList<dev.openstream.tv.data.api.XmltvProgramme>()
        XmltvParser.parseString(xml) { out.add(it) }
        assertEquals(1, out.size)
        assertEquals(out[0].startUtc + 3600_000L, out[0].endUtc)
    }

    @Test
    fun skipsProgrammesWithoutChannel() {
        val xml = """<tv><programme start="20240101120000 +0000"><title>X</title></programme></tv>"""
        val n = XmltvParser.parseString(xml) { }
        assertEquals(0, n)
    }

    @Test
    fun parsesLargeGuideQuickly() {
        val sb = StringBuilder("<tv>")
        val fmt = java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US)
        fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val base = 1704067200L // 2024-01-01 00:00 UTC
        for (i in 0 until 2000) {
            val channel = "ch${i % 100}"
            val startMs = base * 1000L + i * 60_000L
            val start = fmt.format(java.util.Date(startMs))
            val stop = fmt.format(java.util.Date(startMs + 3600_000L))
            sb.append("""<programme start="$start +0000" stop="$stop +0000" channel="$channel"><title>P$i</title></programme>""")
        }
        sb.append("</tv>")
        val out = ArrayList<String>()
        val count = XmltvParser.parseString(sb.toString()) { out.add(it.title) }
        assertEquals(2000, count)
        assertTrue(out.contains("P1999"))
    }
}
