package dev.openstream.tv

import dev.openstream.tv.data.api.XtreamClient
import dev.openstream.tv.data.repo.ContentRepository
import dev.openstream.tv.util.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class FormatTest {

    @Test
    fun formatsDurations() {
        assertEquals("00:00", Format.duration(0))
        assertEquals("00:05", Format.duration(5_000))
        assertEquals("12:34", Format.duration(754_000))
        assertEquals("1:02:05", Format.duration(3_725_000))
    }

    @Test
    fun formatsHumanDurations() {
        assertEquals("", Format.durationHuman(0))
        assertEquals("45 min", Format.durationHuman(2700))
        assertEquals("1h", Format.durationHuman(3600))
        assertEquals("1h 30m", Format.durationHuman(5400))
    }

    @Test
    fun clockUsesTimezone() {
        val utc = Format.clock(1704110400000L, TimeZone.getTimeZone("UTC"))
        assertEquals("12:00", utc)
        val plus2 = Format.clock(1704110400000L, TimeZone.getTimeZone("GMT+02:00"))
        assertEquals("14:00", plus2)
    }

    @Test
    fun epochConversion() {
        assertEquals(1704110400000L, Format.epochSecondsToMillis(1704110400))
        assertEquals(1704110400000L, Format.epochSecondsToMillis(1704110400000L))
        assertEquals(0L, Format.epochSecondsToMillis(0))
    }

    @Test
    fun normalizesServerUrls() {
        assertEquals("http://host:8080", XtreamClient.normalizeBase("host:8080"))
        assertEquals("http://host:8080", XtreamClient.normalizeBase("http://host:8080/"))
        assertEquals("http://host:8080", XtreamClient.normalizeBase("http://host:8080/player_api.php?username=a&password=b"))
        assertEquals("http://host:8080", XtreamClient.normalizeBase("http://host:8080/get.php?type=m3u"))
        assertEquals("https://host:443/panel", XtreamClient.normalizeBase("https://host:443/panel/player_api.php"))
        assertEquals("http://host", XtreamClient.normalizeBase("  http://host  "))
        assertEquals("http://Host:8080", XtreamClient.normalizeBase("Http://Host:8080/"))
        assertEquals("https://host.tld", XtreamClient.normalizeBase("HTTPS://host.tld/player_api.php/?username=u"))
        assertEquals("http://host.tld:8080", XtreamClient.normalizeBase("http://host.tld:8080/c/"))
        assertEquals("http://host.tld:8080", XtreamClient.normalizeBase("http://host.tld:8080//player_api.php"))
        assertEquals("http://host.tld:8080", XtreamClient.normalizeBase("  http://host.tld:8080/\n"))
    }

    @Test
    fun detectsAdultNames() {
        assertTrue(ContentRepository.isAdultName("Adult Movies"))
        assertTrue(ContentRepository.isAdultName("XXX 18+"))
        assertTrue(ContentRepository.isAdultName("For Adults"))
        assertFalse(ContentRepository.isAdultName("Sports"))
        assertFalse(ContentRepository.isAdultName("Children"))
    }

    @Test
    fun buildsStreamUrls() {
        val c = XtreamClient("http://host:8080", "user", "pass", "UA").withAllowedFormats("m3u8,ts")
        assertEquals("http://host:8080/live/user/pass/123.m3u8", c.liveUrl("123"))
        assertEquals("http://host:8080/movie/user/pass/456.mkv", c.movieUrl("456", "mkv"))
        assertEquals("http://host:8080/series/user/pass/789.mp4", c.seriesUrl("789", "mp4"))
        val tsOnly = XtreamClient("http://host:8080", "user", "pass").withAllowedFormats("ts")
        assertEquals("http://host:8080/live/user/pass/123.ts", tsOnly.liveUrl("123"))
        val special = XtreamClient("http://host:8080", "u 1", "p#2").withAllowedFormats("m3u8")
        assertEquals("http://host:8080/live/u%201/p%232/9.m3u8", special.liveUrl("9"))
    }

    @Test
    fun buildsTimeshiftUrl() {
        val c = XtreamClient("http://host:8080", "user", "pass").withAllowedFormats("ts")
        // 2024-01-01 12:00 UTC
        val url = c.timeshiftUrl("55", 1704110400000L, 60, "UTC")
        assertEquals("http://host:8080/timeshift/user/pass/60/2024-01-01:12-00/55.ts", url)
    }

    @Test
    fun parsesDurations() {
        assertEquals(5400, XtreamClient.parseDurationToSecs("01:30:00"))
        assertEquals(5400, XtreamClient.parseDurationToSecs("90:00"))
        assertEquals(5400, XtreamClient.parseDurationToSecs("90"))
        assertEquals(0, XtreamClient.parseDurationToSecs(""))
    }

    @Test
    fun formatsRatingsAndHidesZeroOrInvalid() {
        assertEquals("", Format.ratingStars(""))
        assertEquals("", Format.ratingStars("   "))
        assertEquals("", Format.ratingStars("0"))
        assertEquals("", Format.ratingStars("0.0"))
        assertEquals("", Format.ratingStars("0.00"))
        assertEquals("", Format.ratingStars("-1"))
        assertEquals("", Format.ratingStars("55.0"))
        assertEquals("", Format.ratingStars("10.1"))
        assertEquals("", Format.ratingStars("NaN"))
        assertEquals("", Format.ratingStars("Infinity"))
        assertEquals("", Format.ratingStars("N/A"))
        assertEquals("7.5", Format.ratingStars("7.5"))
        assertEquals("10.0", Format.ratingStars("10"))
        assertEquals("8.0", Format.ratingStars("8"))
        assertEquals("6.3", Format.ratingStars(" 6.34 "))
    }

    @Test
    fun supportsEnglishAndFrenchAndLocalizesDayLabels() {
        assertTrue(dev.openstream.tv.util.Languages.supportedTags.contains("en"))
        assertTrue(dev.openstream.tv.util.Languages.supportedTags.contains("fr"))
        val today = Format.startOfDay(System.currentTimeMillis())
        assertEquals("Aujourd'hui", Format.dayLabel(today, "Aujourd'hui", "Hier", "Demain"))
        assertEquals("Hier", Format.dayLabel(today - Format.DAY, "Aujourd'hui", "Hier", "Demain"))
        assertEquals("Demain", Format.dayLabel(today + Format.DAY, "Aujourd'hui", "Hier", "Demain"))
    }

    @Test
    fun formatsNetworkRates() {
        assertEquals("0 KB/s", Format.netRate(-100L))
        assertEquals("0 KB/s", Format.netRate(0L))
        assertEquals("1 KB/s", Format.netRate(1024L))
        assertEquals("420 KB/s", Format.netRate(420L * 1024L))
        assertEquals("1.0 MB/s", Format.netRate(1_048_576L))
        assertEquals("2.5 MB/s", Format.netRate((2.5 * 1_048_576.0).toLong()))
    }
}
