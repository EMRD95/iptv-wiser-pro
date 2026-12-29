package dev.openstream.tv

import dev.openstream.tv.data.api.M3uParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {

    @Test
    fun parsesAttributesGroupAndName() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-id="chan1" tvg-logo="http://logo/1.png" group-title="Sports",Channel One
            http://example.com/live/user/pass/1.ts
        """.trimIndent()
        val res = M3uParser.parse(text)
        assertEquals(1, res.entries.size)
        val e = res.entries[0]
        assertEquals("Channel One", e.name)
        assertEquals("chan1", e.tvgId)
        assertEquals("http://logo/1.png", e.logo)
        assertEquals("Sports", e.group)
        assertEquals("live", e.kind)
        assertEquals("http://example.com/live/user/pass/1.ts", e.url)
    }

    @Test
    fun handlesCommaInsideQuotedTitle() {
        val text = "#EXTM3U\n#EXTINF:-1 tvg-name=\"A, B\" group-title=\"News\",Real, Name\nhttp://x/y.ts\n"
        val e = M3uParser.parse(text).entries[0]
        assertEquals("Real, Name", e.name)
    }

    @Test
    fun detectsVodByExtensionAndPath() {
        val text = """
            #EXTM3U
            #EXTINF:-1 group-title="Movies",Big Buck Bunny
            http://example.com/movie/user/pass/123.mp4
            #EXTINF:-1 group-title="Movies",Some MKV
            http://example.com/files/other.mkv
            #EXTINF:-1 group-title="Live",Channel
            http://example.com/live/user/pass/1.m3u8
        """.trimIndent()
        val res = M3uParser.parse(text)
        assertEquals(3, res.entries.size)
        assertEquals("movie", res.entries[0].kind)
        assertEquals("mp4", res.entries[0].containerExtension)
        assertEquals("movie", res.entries[1].kind)
        assertEquals("mkv", res.entries[1].containerExtension)
        assertEquals("live", res.entries[2].kind)
    }

    @Test
    fun detectsSeriesPath() {
        val text = "#EXTM3U\n#EXTINF:-1 group-title=\"Shows\",Show S01E02\nhttp://example.com/series/u/p/55.mp4\n"
        val e = M3uParser.parse(text).entries[0]
        assertEquals("series", e.kind)
    }

    @Test
    fun readsEpgUrlFromHeader() {
        val text = "#EXTM3U x-tvg-url=\"http://example.com/epg.xml.gz\"\n#EXTINF:-1,Chan\nhttp://x/1.ts\n"
        val res = M3uParser.parse(text)
        assertEquals("http://example.com/epg.xml.gz", res.epgUrl)
    }

    @Test
    fun readsVlcOptions() {
        val text = """
            #EXTM3U
            #EXTINF:-1 group-title="G",Chan
            #EXTVLCOPT:http-user-agent=CustomAgent/1.0
            #EXTVLCOPT:http-referrer=http://ref.example
            http://x/stream.ts
        """.trimIndent()
        val e = M3uParser.parse(text).entries[0]
        assertEquals("CustomAgent/1.0", e.userAgent)
        assertEquals("http://ref.example", e.referer)
    }

    @Test
    fun handlesCrlfBomAndBlankLines() {
        val text = "\uFEFF#EXTM3U\r\n\r\n#EXTINF:-1,Chan A\r\nhttp://x/a.ts\r\n#EXTINF:-1,Chan B\r\nhttp://x/b.ts\r\n"
        val res = M3uParser.parse(text)
        assertEquals(2, res.entries.size)
        assertEquals("Chan A", res.entries[0].name)
        assertEquals("Chan B", res.entries[1].name)
    }

    @Test
    fun handlesExtGrpAndMissingGroupTitle() {
        val text = "#EXTM3U\n#EXTINF:-1,Chan\n#EXTGRP:Kids\nhttp://x/c.ts\n"
        val e = M3uParser.parse(text).entries[0]
        assertEquals("Kids", e.group)
    }

    @Test
    fun keepsBareUrls() {
        val res = M3uParser.parse("#EXTM3U\nhttp://x/a.ts\n")
        assertEquals(1, res.entries.size)
        assertEquals("a", res.entries[0].name)
    }

    @Test
    fun parsesSeriesEpisodeTitles() {
        val parsed = M3uParser.parseSeriesEpisode("The Show S02E10 - Finale")
        assertNotNull(parsed)
        assertEquals("The Show", parsed!!.first)
        assertEquals(2, parsed.second)
        assertEquals(10, parsed.third)

        val parsed2 = M3uParser.parseSeriesEpisode("Show 1x02")
        assertNull(parsed2)

        val parsed3 = M3uParser.parseSeriesEpisode("Documentary")
        assertNull(parsed3)
    }

    @Test
    fun parsesKodiPropDrmAndResetsBetweenEntries() {
        val text = """
            #EXTM3U
            #EXTINF:-1 group-title="DRM",ClearKey Chan
            #KODIPROP:inputstream.adaptive.manifest_type=mpd
            #KODIPROP:inputstream.adaptive.license_type=org.w3.clearkey
            #KODIPROP:inputstream.adaptive.license_key=00112233445566778899aabbccddeeff:ffeeddccbbaa99887766554433221100
            #KODIPROP:inputstream.adaptive.stream_headers=User-Agent=MyAgent/2.0&Referer=https://example.com/
            https://cdn.example.com/live/manifest.mpd
            #EXTINF:-1 group-title="Plain",Normal Chan
            https://cdn.example.com/live/plain.m3u8
            #EXTINF:-1 group-title="DRM",Widevine Chan
            #KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha
            #KODIPROP:inputstream.adaptive.license_key=https://lic.example.com/wv|Origin=https://example.com|R{SSM}|
            https://cdn.example.com/wv/index
        """.trimIndent()
        val entries = M3uParser.parse(text).entries
        assertEquals(3, entries.size)

        val ck = entries[0]
        assertEquals("org.w3.clearkey", ck.drmType)
        assertEquals("00112233445566778899aabbccddeeff:ffeeddccbbaa99887766554433221100", ck.drmKey)
        assertEquals("mpd", ck.manifestType)
        assertEquals("MyAgent/2.0", ck.userAgent)
        assertEquals("https://example.com/", ck.referer)

        val plain = entries[1]
        assertEquals("", plain.drmType)
        assertEquals("", plain.drmKey)
        assertEquals("", plain.manifestType)
        assertEquals("", plain.userAgent)
        assertEquals("", plain.referer)

        val wv = entries[2]
        assertEquals("com.widevine.alpha", wv.drmType)
        assertEquals("https://lic.example.com/wv|Origin=https://example.com|R{SSM}|", wv.drmKey)
    }

    @Test
    fun drmHelperConvertsClearKeyHexJsonAndHeaders() {
        val helper = dev.openstream.tv.ui.player.DrmHelper
        assertEquals("clearkey", helper.normalizeScheme("org.w3.clearkey"))
        assertEquals("widevine", helper.normalizeScheme("com.widevine.alpha"))
        assertEquals("clearkey", helper.normalizeScheme("", "00112233445566778899aabbccddeeff:ffeeddccbbaa99887766554433221100"))
        assertEquals("", helper.normalizeScheme("", "not-a-key"))

        val json = helper.buildClearKeyJson("00112233445566778899aabbccddeeff:ffeeddccbbaa99887766554433221100")
        assertNotNull(json)
        assertTrue(json!!.contains("\"kty\":\"oct\""))
        assertTrue(json.contains("\"kid\":\"ABEiM0RVZneImaq7zN3u_w\""))
        assertTrue(json.contains("\"k\":\"_-7dzLuqmYh3ZlVEMyIRAA\""))
        assertTrue(json.contains("\"type\":\"temporary\""))

        val rawJson = """{"keys":[{"kty":"oct","k":"abc","kid":"def"}],"type":"temporary"}"""
        assertEquals(rawJson, helper.buildClearKeyJson(rawJson))
        assertNull(helper.buildClearKeyJson("https://license.example.com/ck"))

        val (licUrl, licHeaders) = helper.parseLicenseKeyAndHeaders("https://lic.example.com/wv|User-Agent=UA1&Referer=https://ref|R{SSM}|")
        assertEquals("https://lic.example.com/wv", licUrl)
        assertEquals("UA1", licHeaders["User-Agent"])
        assertEquals("https://ref", licHeaders["Referer"])

        assertEquals("mpd", helper.resolveMimeHint("https://host/stream?id=1", "mpd"))
        assertEquals("mpd", helper.resolveMimeHint("https://host/live/ch1.mpd?token=abc", ""))
        assertEquals("hls", helper.resolveMimeHint("https://host/live/ch1.m3u8", ""))
        assertEquals("ss", helper.resolveMimeHint("https://host/live/ch1.ism/Manifest", ""))
        assertEquals("ss", helper.resolveMimeHint("https://host/live/ch1", "ism"))
        assertEquals("hls", helper.resolveMimeHint("https://host/live/ch1.isml/manifest(format=m3u8)", ""))
        assertEquals("mpd", helper.resolveMimeHint("https://host/live/ch1.isml/manifest(format=mpd-time-csf)", ""))
        assertEquals("", helper.resolveMimeHint("https://host/live/ch1.ts", ""))
    }

    @Test
    fun engineSelectorRespectsPinsAndAutoRoutesByFormat() {
        val sel = dev.openstream.tv.ui.player.EngineSelector
        // Auto routes DRM, SmoothStreaming, and DASH to ExoPlayer; everything else to mpv.
        assertEquals("exo", sel.resolve("auto", "https://host/live.mpd", "org.w3.clearkey", "0011:2233", "mpd"))
        assertEquals("exo", sel.resolve("auto", "https://host/live.ism/Manifest"))
        assertEquals("exo", sel.resolve("auto", "https://host/live.mpd"))
        assertEquals("mpv", sel.resolve("auto", "https://host/live.isml/manifest(format=m3u8)"))
        assertEquals("mpv", sel.resolve("auto", "https://host/live.m3u8"))
        assertEquals("mpv", sel.resolve("auto", "https://host/live/12345.ts"))
        assertEquals("mpv", sel.resolve("auto", "https://host/movie/abc.mkv"))

        // Explicit user pins are never silently overridden (when mpv is available).
        assertEquals("mpv", sel.resolve("mpv", "https://host/live.mpd", "org.w3.clearkey", "0011:2233", "mpd"))
        assertEquals("exo", sel.resolve("exo", "https://host/live/12345.ts"))

        // Devices without libmpv (< API 26) always use ExoPlayer.
        assertEquals("exo", sel.resolve("mpv", "https://host/live/12345.ts", mpvAvailable = false))
    }

    @Test
    fun parsesManyChannels() {
        val sb = StringBuilder("#EXTM3U\n")
        for (i in 1..500) {
            sb.append("#EXTINF:-1 tvg-id=\"c$i\" group-title=\"G${i % 10}\",Channel $i\nhttp://h/live/u/p/$i.ts\n")
        }
        val res = M3uParser.parse(sb.toString())
        assertEquals(500, res.entries.size)
        assertTrue(res.entries.all { it.kind == "live" })
    }

    @Test
    fun parseStreamHandlesBomCrlfDrmAndHeaderFallback() {
        val raw = "\uFEFF#EXTM3U x-tvg-url=\"\" url-tvg=\"https://epg.example/guide.xml.gz\"\r\n" +
            "#EXTINF:-1 tvg-id=\"ch1\" group-title=\"DRM\",Test ClearKey\r" +
            "#KODIPROP:inputstream.adaptive.license_type=org.w3.clearkey\r\n" +
            "#KODIPROP:inputstream.adaptive.license_key=00112233445566778899aabbccddeeff:ffeeddccbbaa99887766554433221100\r\n" +
            "#KODIPROP:inputstream.adaptive.manifest_type=mpd\r\n" +
            "https://cdn.example/live.mpd\r\n"
        val items = ArrayList<dev.openstream.tv.data.api.M3uEntry>()
        val epg = M3uParser.parseStream(raw.byteInputStream(Charsets.UTF_8)) { items.add(it) }
        assertEquals("https://epg.example/guide.xml.gz", epg)
        assertEquals(1, items.size)
        assertEquals("Test ClearKey", items[0].name)
        assertEquals("org.w3.clearkey", items[0].drmType)
        assertEquals("mpd", items[0].manifestType)
    }
}
