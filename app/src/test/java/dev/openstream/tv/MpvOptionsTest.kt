package dev.openstream.tv

import dev.openstream.tv.ui.player.AspectHelper
import dev.openstream.tv.ui.player.AspectMode
import dev.openstream.tv.ui.player.EngineFactory
import dev.openstream.tv.ui.player.MpvEngine
import dev.openstream.tv.ui.player.MpvOptions
import dev.openstream.tv.ui.player.PipHelper
import dev.openstream.tv.ui.player.ShuffleQueue
import dev.openstream.tv.ui.player.SwipePhysics
import dev.openstream.tv.ui.player.nextChannelIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvOptionsTest {

    private fun req(url: String = "http://host/live/user/pass/123.ts", live: Boolean = true, bufferMs: Int = 3000) =
        MpvOptions.Request(url, "OpenStream/1.0", mapOf("Referer" to "http://host/"), live, bufferMs)

    private fun map(options: List<Pair<String, String>>): Map<String, String> = options.toMap()

    @Test
    fun directProfileIsHardwareSurface() {
        val m = map(MpvOptions.build(req(), 0))
        assertEquals("mediacodec_embed", m["vo"])
        assertEquals("mediacodec", m["hwdec"])
        assertEquals("android", m["gpu-context"])
        assertEquals(MpvOptions.HWDEC_CODECS, m["hwdec-codecs"])
    }

    @Test
    fun profilesFallBackToSoftware() {
        val gpu = map(MpvOptions.build(req(), 1))
        assertEquals("gpu", gpu["vo"])
        assertEquals("mediacodec", gpu["hwdec"])
        val sw = map(MpvOptions.build(req(), 2))
        assertEquals("gpu", sw["vo"])
        assertEquals("no", sw["hwdec"])
        // Index is clamped, never throws.
        assertEquals(sw["vo"], map(MpvOptions.build(req(), 99))["vo"])
    }

    @Test
    fun iptvEssentialsAreAlwaysSet() {
        for (profile in MpvOptions.PROFILES.indices) {
            val m = map(MpvOptions.build(req(), profile))
            assertEquals("yes", m["cache"])
            assertEquals("no", m["ytdl"])
            assertEquals("no", m["config"])
            assertEquals("no", m["osc"])
            assertEquals("audiotrack", m["ao"])
            assertEquals("30", m["network-timeout"])
            assertTrue(m["stream-lavf-o"]!!.contains("reconnect=1"))
            assertEquals("OpenStream/1.0", m["user-agent"])
            assertEquals("Referer: http://host/", m["http-header-fields"])
            assertEquals("yes", m["sub-create-cc-track"])
            assertEquals("yes", m["keepaspect"])
            assertEquals("no", m["keep-open"])
        }
    }

    @Test
    fun liveAndVodBuffersDiffer() {
        val live = map(MpvOptions.build(req(live = true, bufferMs = 3000), 0))
        val vod = map(MpvOptions.build(req(live = false, bufferMs = 15000), 0))
        assertEquals("3", live["cache-secs"])
        assertEquals("3", live["demuxer-readahead-secs"])
        assertEquals("16777216", live["demuxer-max-bytes"])
        assertEquals("4194304", live["demuxer-max-back-bytes"])
        assertEquals("no", live["cache-pause-initial"])
        assertEquals("0.5", live["cache-pause-wait"])
        assertEquals("1048576", live["demuxer-lavf-probesize"])
        assertEquals("2", live["demuxer-lavf-analyzeduration"])
        assertEquals("15", vod["cache-secs"])
        assertEquals("100663296", vod["demuxer-max-bytes"])
        assertFalse(vod.containsKey("demuxer-lavf-probesize"))
        assertFalse(vod.containsKey("demuxer-lavf-analyzeduration"))
        assertFalse(vod.containsKey("cache-pause-initial"))
        // Buffer values are clamped.
        assertEquals("1", map(MpvOptions.build(req(live = true, bufferMs = 0), 0))["cache-secs"])
        assertEquals("30", map(MpvOptions.build(req(live = false, bufferMs = 999000), 0))["cache-secs"])
    }

    @Test
    fun tlsVerificationIsOptIn() {
        val off = map(MpvOptions.build(req(), 0))
        assertEquals("no", off["tls-verify"])
        assertFalse(off.containsKey("tls-ca-file"))

        val on = map(
            MpvOptions.build(
                MpvOptions.Request("http://h/live/u/p/1.ts", "ua", emptyMap(), true, 3000, verifyTls = true, caFile = "/data/x.pem"),
                0
            )
        )
        assertEquals("yes", on["tls-verify"])
        assertEquals("/data/x.pem", on["tls-ca-file"])
    }

    @Test
    fun hlsDoesNotReconnectStreamed() {
        val hls = map(MpvOptions.build(req(url = "https://host/live/u/p/1.m3u8?token=x", live = true), 0))
        val lavf = hls["stream-lavf-o"]!!
        assertTrue(lavf.contains("reconnect=1"))
        assertTrue(lavf.contains("reconnect_on_http_error=5xx"))
        assertFalse("HLS must not use reconnect_streamed", lavf.contains("reconnect_streamed"))
        val ts = map(MpvOptions.build(req(url = "http://host/live/u/p/1.ts", live = true), 0))
        assertTrue(ts["stream-lavf-o"]!!.contains("reconnect_streamed=1"))
    }

    @Test
    fun headersAndAgentOptional() {
        val m = map(MpvOptions.build(MpvOptions.Request("u", "", emptyMap(), false, 5000), 0))
        assertFalse(m.containsKey("user-agent"))
        assertFalse(m.containsKey("http-header-fields"))
    }

    @Test
    fun subtitlesAreDisabledByDefaultUnlessLanguageConfigured() {
        val defaultOpts = map(MpvOptions.build(MpvOptions.Request("u", "", emptyMap(), false, 5000, subtitleLang = ""), 0))
        assertEquals("no", defaultOpts["sid"])
        assertFalse(defaultOpts.containsKey("slang"))

        val frOpts = map(MpvOptions.build(MpvOptions.Request("u", "", emptyMap(), false, 5000, subtitleLang = " fr "), 0))
        assertEquals("auto", frOpts["sid"])
        assertEquals("fr", frOpts["slang"])
    }

    @Test
    fun audioLanguagesFollowLocaleWithBibliographicAliasesAndEnglishFallback() {
        val langs = dev.openstream.tv.util.Languages
        assertEquals(listOf("fr", "fra", "fre", "en", "eng"), langs.preferredAudioLanguages(java.util.Locale.FRENCH))
        assertEquals(listOf("de", "deu", "ger", "en", "eng"), langs.preferredAudioLanguages(java.util.Locale.GERMAN))
        assertEquals(listOf("ar", "ara", "en", "eng"), langs.preferredAudioLanguages(java.util.Locale.forLanguageTag("ar")))
        assertEquals(listOf("en", "eng"), langs.preferredAudioLanguages(java.util.Locale.ENGLISH))

        val base = MpvOptions.Request("u", "", emptyMap(), false, 5000)
        assertFalse(map(MpvOptions.build(base, 0)).containsKey("alang"))
        val withAudio = base.copy(audioLang = "fr,fra,fre,en,eng")
        assertEquals("fr,fra,fre,en,eng", map(MpvOptions.build(withAudio, 0))["alang"])
        assertFalse(MpvEngine.canReuseCore(base, withAudio))
    }

    @Test
    fun aspectHelperRespectsOriginalRatioOnWidePhone() {
        // 16:9 content inside a 20:9 phone screen (2400x1080) must letterbox, not stretch.
        assertEquals(1920 to 1080, AspectHelper.computeSize(AspectMode.AUTO, 2400, 1080, 16f / 9f))
        assertEquals(1920 to 1080, AspectHelper.computeSize(AspectMode.FIT, 2400, 1080, 16f / 9f))
        assertEquals(2400 to 1080, AspectHelper.computeSize(AspectMode.FILL, 2400, 1080, 16f / 9f))
        assertEquals(2400 to 1350, AspectHelper.computeSize(AspectMode.ZOOM, 2400, 1080, 16f / 9f))
        assertEquals(1440 to 1080, AspectHelper.computeSize(AspectMode.R4_3, 2400, 1080, 16f / 9f))
        assertEquals(1920 to 1080, AspectHelper.computeSize(AspectMode.R16_9, 2400, 1080, 4f / 3f))
    }

    @Test
    fun aspectHelperHandles4x3AndPortraitContent() {
        // 4:3 content on a 16:9 TV
        assertEquals(1440 to 1080, AspectHelper.computeSize(AspectMode.FIT, 1920, 1080, 4f / 3f))
        assertEquals(1920 to 1440, AspectHelper.computeSize(AspectMode.ZOOM, 1920, 1080, 4f / 3f))
        // 9:16 portrait video on landscape phone
        assertEquals(608 to 1080, AspectHelper.computeSize(AspectMode.FIT, 2400, 1080, 9f / 16f))
        // Unknown aspect stays container-sized safely
        assertEquals(2400 to 1080, AspectHelper.computeSize(AspectMode.AUTO, 2400, 1080, 0f))
    }

    @Test
    fun mpvCoreReuseMatchesOptionsIgnoringUrl() {
        val ch1 = MpvOptions.Request("http://host/live/u/p/1.ts", "ua", emptyMap(), true, 15_000)
        val ch2 = MpvOptions.Request("http://host/live/u/p/2.m3u8", "ua", emptyMap(), true, 15_000)
        val diffUa = MpvOptions.Request("http://host/live/u/p/2.ts", "other-ua", emptyMap(), true, 15_000)
        val vod = MpvOptions.Request("http://host/movie/u/p/2.mp4", "ua", emptyMap(), false, 15_000)
        assertFalse(MpvEngine.canReuseCore(null, ch1))
        assertTrue(MpvEngine.canReuseCore(ch1, ch2))
        assertFalse(MpvEngine.canReuseCore(ch1, diffUa))
        assertFalse(MpvEngine.canReuseCore(ch1, vod))
    }

    @Test
    fun nextChannelIndexWrapsAroundCleanly() {
        assertEquals(0, nextChannelIndex(0, 1, 0))
        assertEquals(0, nextChannelIndex(0, 1, 1))
        assertEquals(1, nextChannelIndex(0, 1, 5))
        assertEquals(0, nextChannelIndex(4, 1, 5))
        assertEquals(4, nextChannelIndex(0, -1, 5))
        assertEquals(2, nextChannelIndex(3, -1, 5))
    }

    @Test
    fun pipHelperClampsAspectRatiosForAndroid() {
        assertEquals(1778 to 1000, PipHelper.clampedAspectRatio(16f / 9f))
        assertEquals(1778 to 1000, PipHelper.clampedAspectRatio(0f))
        assertEquals(1333 to 1000, PipHelper.clampedAspectRatio(4f / 3f))
        assertEquals(2380 to 1000, PipHelper.clampedAspectRatio(5.0f))
        assertEquals(420 to 1000, PipHelper.clampedAspectRatio(0.1f))
    }

    @Test
    fun shuffleQueueAvoidsRepeatsAndSupportsHistoryBack() {
        val q = ShuffleQueue(kotlin.random.Random(42))
        val seen = mutableSetOf(0)
        var cur = 0
        repeat(4) {
            cur = q.next(5, cur)
            assertTrue("Expected non-repeating index, got $cur in $seen", seen.add(cur))
        }
        assertEquals(5, seen.size)
        val prev = q.prev()
        assertTrue(prev != null && prev in 0..4)
        // Edge cases
        assertEquals(0, q.next(1, 0))
        assertEquals(0, q.next(0, 0))
    }

    @Test
    fun shuffleQueueCoversFullLargeRangeUniformly() {
        val q = ShuffleQueue(kotlin.random.Random(123))
        val picks = mutableListOf<Int>()
        var cur = 0
        repeat(100) {
            cur = q.next(10_000, cur)
            picks.add(cur)
        }
        assertEquals("Expected 100 distinct picks", 100, picks.toSet().size)
        // Must reach well beyond the old 1500-channel cap and span multiple quarters of the playlist.
        assertTrue("Expected picks > 5000, max=${picks.maxOrNull()}", picks.maxOrNull()!! > 5000)
        assertTrue("Expected picks in all quarters", (0..3).all { bucket -> picks.any { it / 2500 == bucket } })
    }

    @Test
    fun shuffleQueuePeekDoesNotMutateHistoryUntilCommit() {
        val q = ShuffleQueue(kotlin.random.Random(7))
        val peeked = q.peekNext(10, 0)
        assertTrue(peeked in 1..9)
        assertEquals(null, q.peekPrev())
        q.commit(10, peeked, 0)
        assertEquals(0, q.peekPrev())
        assertEquals(0, q.prev())
        assertEquals(peeked, q.next(10, 0))
    }

    @Test
    fun shuffleQueueWalksBackAndForwardThroughExactSameSequence() {
        val q = ShuffleQueue(kotlin.random.Random(99))
        val path = mutableListOf(42)
        var cur = 42
        repeat(10) {
            cur = q.next(1_000, cur)
            path.add(cur)
        }
        // Go back all 10 steps — must land on every visited channel including the starting one (42).
        for (i in 9 downTo 0) {
            val back = q.prev()
            assertEquals("Step back to $i", path[i], back)
            cur = back!!
        }
        assertEquals(null, q.prev())
        // Go forward all 10 steps — must replay the exact same 10 channels in order.
        for (i in 1..10) {
            assertEquals("peekNext at $i", path[i], q.peekNext(1_000, cur))
            val fwd = q.next(1_000, cur)
            assertEquals("Step forward to $i", path[i], fwd)
            cur = fwd
        }
        // Stepping past the tip picks a brand-new unvisited channel.
        val after = q.next(1_000, cur)
        assertFalse("Expected new unvisited channel after replay", path.contains(after))
    }

    @Test
    fun swipePhysicsCommitsOnDistanceOrSameDirectionFlick() {
        assertFalse(SwipePhysics.shouldCommit(-80f, -100f, 1000))
        assertTrue(SwipePhysics.shouldCommit(-250f, -50f, 1000))
        assertTrue(SwipePhysics.shouldCommit(-40f, -1100f, 1000))
        // Opposite velocity (user dragged up then reversed down) must NOT commit.
        assertFalse(SwipePhysics.shouldCommit(-40f, 1100f, 1000))
        assertFalse(SwipePhysics.shouldCommit(0f, 0f, 0))
    }

    @Test
    fun mpvSubtitleOptionsAndBitmapDetection() {
        val m = map(
            MpvOptions.build(
                MpvOptions.Request("http://host/movie/u/p/1.mkv", "ua", emptyMap(), false, 15_000, subtitleLang = "fre", subtitleSizeSp = 20),
                0
            )
        )
        assertEquals("yes", m["sub-visibility"])
        assertEquals("fuzzy", m["sub-auto"])
        assertEquals("/system/fonts", m["sub-fonts-dir"])
        assertEquals("60", m["sub-font-size"])
        assertEquals("fre", m["slang"])
        assertTrue(MpvOptions.shouldUseOverlaySubtitles(0))
        assertFalse(MpvOptions.shouldUseOverlaySubtitles(1))
        assertFalse(MpvOptions.shouldUseOverlaySubtitles(2))
        assertTrue(MpvOptions.isBitmapSubtitleCodec("hdmv_pgs_subtitle"))
        assertTrue(MpvOptions.isBitmapSubtitleCodec("DVD_SUBTITLE"))
        assertTrue(MpvOptions.isBitmapSubtitleCodec("dvb_subtitle"))
        assertFalse(MpvOptions.isBitmapSubtitleCodec("subrip"))
        assertFalse(MpvOptions.isBitmapSubtitleCodec("ass"))
        assertFalse(MpvOptions.isBitmapSubtitleCodec(""))
        assertEquals(24, MpvOptions.subtitleFontSizeForMpv(4))
        assertEquals(120, MpvOptions.subtitleFontSizeForMpv(60))
        // TV auto-scaling boosts legibility from couch distance while keeping phone size intact.
        assertEquals(16f, MpvOptions.effectiveSubtitleSizeSp(16, isTv = false), 0.01f)
        assertEquals(25.6f, MpvOptions.effectiveSubtitleSizeSp(16, isTv = true), 0.01f)
        assertEquals(48, MpvOptions.subtitleFontSizeForMpv(16, isTv = false))
        assertEquals(76, MpvOptions.subtitleFontSizeForMpv(16, isTv = true))
        assertEquals("mpv", EngineFactory.ENGINES.first())
    }

    @Test
    fun seekHelperStepsProgressivelyAndFormatsDeltas() {
        val s = dev.openstream.tv.ui.player.SeekHelper
        assertEquals(30_000L, s.stepMs(0))
        assertEquals(30_000L, s.stepMs(2))
        assertEquals(60_000L, s.stepMs(3))
        assertEquals(120_000L, s.stepMs(7))
        assertEquals(300_000L, s.stepMs(15))

        assertEquals(90_000L, s.applyStep(60_000L, 600_000L, 1, 0))
        assertEquals(0L, s.applyStep(10_000L, 600_000L, -1, 0))
        assertEquals(600_000L, s.applyStep(590_000L, 600_000L, 1, 10))
        assertEquals("+30s", s.formatDelta(30_000L))
        assertEquals("−2:00", s.formatDelta(-120_000L))
        assertEquals("+1:30", s.formatDelta(90_000L))
    }

    @Test
    fun surfaceDestroySnapshotsVodStateWithoutClobberingOnSecondDestroyOrLive() {
        // Active VOD preserves live timestamp, tracks, and paused state.
        val vod = MpvEngine.snapshotForSurfaceDestroy(
            loaded = true,
            isLive = false,
            livePosMs = 245_000L,
            cachedPosMs = 240_000L,
            existingPendingSeekMs = -1L,
            audioTrackId = 2,
            existingPendingAudioId = -1,
            subtitleTrackId = 3,
            existingPendingSubId = -1,
            paused = false
        )
        assertEquals(245_000L, vod?.seekMs)
        assertEquals(2, vod?.audioTrackId)
        assertEquals(3, vod?.subtitleTrackId)
        assertFalse(vod!!.wasPaused)

        // Falls back to cached timePosMs when mpv returns 0 during pause/teardown.
        val fallback = MpvEngine.snapshotForSurfaceDestroy(
            loaded = true,
            isLive = false,
            livePosMs = 0L,
            cachedPosMs = 180_000L,
            existingPendingSeekMs = -1L,
            audioTrackId = 0,
            existingPendingAudioId = 2,
            subtitleTrackId = 0,
            existingPendingSubId = 3,
            paused = true
        )
        assertEquals(180_000L, fallback?.seekMs)
        assertEquals(2, fallback?.audioTrackId)
        assertEquals(3, fallback?.subtitleTrackId)
        assertTrue(fallback!!.wasPaused)

        // Repeated surfaceDestroyed while unloaded or live stream must return null.
        assertEquals(
            null,
            MpvEngine.snapshotForSurfaceDestroy(false, false, 0L, 0L, 180_000L, 0, 2, 0, 3, false)
        )
        assertEquals(
            null,
            MpvEngine.snapshotForSurfaceDestroy(true, true, 90_000L, 90_000L, -1L, 1, -1, 1, -1, false)
        )
    }
}
