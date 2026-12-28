package dev.openstream.tv

import dev.openstream.tv.data.api.XtreamJsonScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class XtreamJsonScannerTest {

    @Test
    fun parsesLiveArrayWithBomEscapesUnicodeAndMixedScalars() {
        val json = "\uFEFF" + """
            [
              {
                "num": "12",
                "name": "Café \"HD\" \\ \u00e9 \uD83D\uDCFA",
                "stream_id": 101,
                "stream_icon": "http://example.invalid/a\/b.png",
                "epg_channel_id": null,
                "category_id": 7,
                "tv_archive": "1",
                "tv_archive_duration": 3,
                "added": 1700000000,
                "is_adult": 0,
                "extra_nested": {"a": [1, 2, "x}y"], "b": true}
              },
              {
                "\u006eame": "Escaped Key Channel",
                "stream_id": "202",
                "num": -5,
                "tv_archive": 0,
                "is_adult": "1"
              },
              {
                "stream_id": "",
                "name": "Ignored empty id"
              }
            ]
        """.trimIndent()
        val rows = ArrayList<List<Any>>()
        val count = XtreamJsonScanner.scanLiveArray(ByteArrayInputStream(json.toByteArray(Charsets.UTF_8))) {
            streamId, name, icon, epgId, catId, num, tvArchive, tvArchiveDur, added, isAdult ->
            rows.add(listOf(streamId, name, icon, epgId, catId, num, tvArchive, tvArchiveDur, added, isAdult))
        }
        assertEquals(2, count)
        assertEquals("101", rows[0][0])
        assertEquals("Café \"HD\" \\ é \uD83D\uDCFA", rows[0][1])
        assertEquals("http://example.invalid/a/b.png", rows[0][2])
        assertEquals("", rows[0][3])
        assertEquals("7", rows[0][4])
        assertEquals(12, rows[0][5])
        assertTrue(rows[0][6] as Boolean)
        assertEquals(3, rows[0][7])
        assertEquals("1700000000", rows[0][8])
        assertFalse(rows[0][9] as Boolean)

        assertEquals("202", rows[1][0])
        assertEquals("Escaped Key Channel", rows[1][1])
        assertEquals(-5, rows[1][5])
        assertTrue(rows[1][9] as Boolean)
    }

    @Test
    fun parsesMovieDefaultsAndLongStrings() {
        val longName = "M".repeat(6000)
        val json = """
            [
              {"stream_id": 55, "name": "$longName", "container_extension": "", "num": "bad", "rating": 7.8, "tmdb_id": 999},
              {"stream_id": "56", "name": "", "container_extension": "mkv", "num": "4", "is_adult": "1"}
            ]
        """.trimIndent()
        val ids = ArrayList<String>()
        val names = ArrayList<String>()
        val exts = ArrayList<String>()
        val nums = ArrayList<Int>()
        val ratings = ArrayList<String>()
        val tmdbs = ArrayList<String>()
        val adults = ArrayList<Boolean>()
        val count = XtreamJsonScanner.scanMovieArray(ByteArrayInputStream(json.toByteArray(Charsets.UTF_8))) {
            id, name, _, _, ext, rating, _, tmdb, num, adult ->
            ids.add(id); names.add(name); exts.add(ext); nums.add(num); ratings.add(rating); tmdbs.add(tmdb); adults.add(adult)
        }
        assertEquals(2, count)
        assertEquals(6000, names[0].length)
        assertEquals("mp4", exts[0])
        assertEquals(0, nums[0])
        assertEquals("7.8", ratings[0])
        assertEquals("999", tmdbs[0])
        assertFalse(adults[0])

        assertEquals("Movie 56", names[1])
        assertEquals("mkv", exts[1])
        assertEquals(4, nums[1])
        assertTrue(adults[1])
    }

    @Test
    fun parsesSeriesBackdropArrayStringAndMalformedInput() {
        val json = """
            [
              {"series_id": 1, "name": "S1", "backdrop_path": ["http://img/1.jpg", "http://img/2.jpg"], "plot": "Line1\nLine2\t\"Q\""},
              {"series_id": 2, "name": "S2", "backdrop_path": "http://img/single.jpg"},
              {"series_id": 3, "name": "S3", "backdrop_path": []}
            ]
        """.trimIndent()
        val backdrops = ArrayList<String>()
        val plots = ArrayList<String>()
        val count = XtreamJsonScanner.scanSeriesArray(ByteArrayInputStream(json.toByteArray(Charsets.UTF_8))) {
            _, _, _, _, plot, _, _, _, _, _, _, backdrop, _, _, _, _, _ ->
            backdrops.add(backdrop); plots.add(plot)
        }
        assertEquals(3, count)
        assertEquals("http://img/1.jpg", backdrops[0])
        assertEquals("Line1\nLine2\t\"Q\"", plots[0])
        assertEquals("http://img/single.jpg", backdrops[1])
        assertEquals("", backdrops[2])

        assertEquals(0, XtreamJsonScanner.scanMovieArray(ByteArrayInputStream("""{"error":"not array"}""".toByteArray())) { _, _, _, _, _, _, _, _, _, _ -> })
        assertEquals(0, XtreamJsonScanner.scanLiveArray(ByteArrayInputStream("[]".toByteArray())) { _, _, _, _, _, _, _, _, _, _ -> })
    }
}
