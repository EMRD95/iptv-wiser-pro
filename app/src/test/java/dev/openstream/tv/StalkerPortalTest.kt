package dev.openstream.tv

import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.api.StalkerClient
import dev.openstream.tv.data.api.StalkerConfig
import dev.openstream.tv.data.api.StalkerException
import dev.openstream.tv.data.repo.SyncState
import dev.openstream.tv.data.transfer.LocalSetupServer
import dev.openstream.tv.data.transfer.TransferPayload
import dev.openstream.tv.ui.LoginActivity
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StalkerPortalTest {

    private lateinit var server: MockWebServer
    private lateinit var app: OpenStreamApp

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("").toString().trimEnd('/')

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(timeoutMs: Long = 4000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            idle()
            if (cond()) return
            Thread.sleep(25)
        }
        idle()
    }

    // -----------------------------------------------------------------------
    // Pure helpers: MAC normalization, endpoint discovery, command cleaning
    // -----------------------------------------------------------------------

    @Test
    fun macNormalizationAndValidation() {
        assertEquals("00:1A:79:AB:CD:EF", StalkerClient.normalizeMac("00:1a:79:ab:cd:ef"))
        assertEquals("00:1A:79:AB:CD:EF", StalkerClient.normalizeMac("00-1A-79-ab-cd-ef"))
        assertEquals("00:1A:79:AB:CD:EF", StalkerClient.normalizeMac("001a79abcdef"))
        assertEquals("00:1A:79:AB:CD:EF", StalkerClient.normalizeMac(" 00 1A 79 AB CD EF "))
        assertNull(StalkerClient.normalizeMac("00:1A:79:ZZ:ZZ:ZZ"))
        assertNull(StalkerClient.normalizeMac("12345"))
        assertNull(StalkerClient.normalizeMac(""))
    }

    @Test
    fun endpointCandidatesCoverCommonStalkerLayouts() {
        val c1 = StalkerClient.endpointCandidates("http://example.com:8080/c/")
        assertTrue(c1.first().endsWith("/c/server/load.php"))
        assertTrue(c1.any { it.endsWith("/portal.php") })
        assertTrue(c1.any { it.endsWith("/stalker_portal/server/load.php") })

        val c2 = StalkerClient.endpointCandidates("http://example.com/custom/portal.php?foo=1")
        assertEquals(listOf("http://example.com/custom/portal.php"), c2)

        val c3 = StalkerClient.endpointCandidates("myportal.tv:8080")
        assertTrue(c3.all { it.startsWith("http://myportal.tv:8080") })
    }

    @Test
    fun commandCleaningAndPlaceholderRejection() {
        assertEquals("http://cdn.example/live/1.ts", StalkerClient.cleanCmd("ffmpeg http://cdn.example/live/1.ts"))
        assertEquals("http://cdn.example/live/2.m3u8", StalkerClient.cleanCmd("ffrt3 http://cdn.example/live/2.m3u8"))
        assertEquals("http://cdn.example/live/3.ts", StalkerClient.cleanCmd("auto ffmpeg http://cdn.example/live/3.ts"))
        assertEquals("http://cdn.example/live/4.ts", StalkerClient.cleanCmd("ffmpeg http://cdn.example/live/4.ts -re -user_agent X"))
        assertFalse(StalkerClient.isDirectlyPlayableUrl("http://localhost/ch/123"))
        assertFalse(StalkerClient.isDirectlyPlayableUrl("http://127.0.0.1/ch/123"))
        assertFalse(StalkerClient.isDirectlyPlayableUrl("/media/file_9.mpg"))
        assertTrue(StalkerClient.isDirectlyPlayableUrl("http://cdn.example/live/1.ts"))
    }

    @Test
    fun stalkerConfigRoundTripsWithoutSchemaChanges() {
        val cfg = StalkerConfig(
            serialNumber = "SN123",
            deviceId = "DEV1",
            deviceId2 = "DEV2",
            signature = "SIG",
            timezone = "Europe/Paris",
            portalType = "vod",
            stbModel = "MAG424",
            login = "alice",
            password = "secret"
        )
        val parsed = StalkerConfig.fromJson(cfg.toJson())
        assertEquals(cfg, parsed)
        assertEquals("", StalkerConfig().toJson())
        assertEquals(StalkerConfig(), StalkerConfig.fromJson(""))
        assertEquals(StalkerConfig(), StalkerConfig.fromJson("plain-password"))
    }

    // -----------------------------------------------------------------------
    // Protocol tests against MockWebServer
    // -----------------------------------------------------------------------

    @Test
    fun autoDetectsEndpointHandlesBomTokenRefreshAndRateLimitRetry() {
        val tokenCounter = AtomicInteger(0)
        val channelAttempts = AtomicInteger(0)
        val seenAuths = ArrayList<String>()
        val macEncoded = URLEncoder.encode("00:1A:79:11:22:33", "UTF-8")

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                assertTrue("Expected MAC cookie in $path, got ${request.getHeader("Cookie")}",
                    request.getHeader("Cookie")?.contains(macEncoded) == true ||
                        request.getHeader("Cookie")?.contains("00%3A1A%3A79%3A11%3A22%3A33") == true
                )
                // Only /stalker_portal/server/load.php exists (tests auto-discovery!)
                if (!path.startsWith("/stalker_portal/server/load.php")) {
                    return MockResponse().setResponseCode(404)
                }
                return when {
                    path.contains("action=handshake") -> {
                        val t = "TOK_${tokenCounter.incrementAndGet()}_1" // contains '1' to guard against false not_valid match!
                        MockResponse().setBody("\uFEFF{\"js\":{\"token\":\"$t\",\"random\":\"abc\",\"not_valid\":0}}")
                    }
                    path.contains("action=get_profile") -> {
                        MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"Europe/Paris\"}}")
                    }
                    path.contains("action=get_main_info") -> {
                        MockResponse().setBody("{\"js\":{\"phone\":\"2030-06-15 00:00:00\",\"status\":\"Active\"}}")
                    }
                    path.contains("action=get_genres") -> {
                        seenAuths.add(request.getHeader("Authorization").orEmpty())
                        if (request.getHeader("Authorization") == "Bearer TOK_1_1") {
                            // Simulate expired token on first protected call.
                            MockResponse().setBody("Authorization failed.")
                        } else {
                            // PHP associative object quirk!
                            MockResponse().setBody("{\"js\":{\"0\":{\"id\":\"*\",\"title\":\"All\"},\"1\":{\"id\":\"10\",\"title\":\"News\",\"censored\":0},\"2\":{\"id\":\"11\",\"title\":\"Adults\",\"censored\":\"1\"}}}")
                        }
                    }
                    path.contains("action=get_all_channels") -> {
                        val attempt = channelAttempts.incrementAndGet()
                        if (attempt == 1) {
                            MockResponse().setResponseCode(429).addHeader("Retry-After", "0")
                        } else {
                            MockResponse().setBody("{\"js\":{\"data\":[{\"id\":\"101\",\"name\":\"Demo News\",\"logo\":\"/stalker_portal/misc/101.png\",\"tv_genre_id\":\"10\",\"number\":\"1\",\"cmd\":\"ffrt http://localhost/ch/101\",\"enable_tv_archive\":1,\"tv_archive_duration\":3,\"censored\":0}]}}")
                        }
                    }
                    else -> MockResponse().setBody("{\"js\":[]}")
                }
            }
        }

        val c = StalkerClient(baseUrl(), "00:1a:79:11:22:33", retryDelayMs = 1L)
        val info = c.login()
        assertEquals("Active", info.status)
        assertEquals("Europe/Paris", info.timezone)
        assertTrue(info.expDate > 0L)
        assertTrue(c.endpointUrl.endsWith("/stalker_portal/server/load.php"))

        // First call gets "Authorization failed." -> auto-handshake -> retry with TOK_2_1!
        val cats = c.liveCategories()
        assertEquals(listOf("10", "11"), cats.map { it.id })
        assertTrue(cats[1].censored)
        assertEquals(listOf("Bearer TOK_1_1", "Bearer TOK_2_1"), seenAuths)

        // First get_all_channels hits HTTP 429 -> retries cleanly!
        val chans = c.liveStreams(cats)
        assertEquals(1, chans.size)
        assertEquals("${baseUrl()}/stalker_portal/misc/101.png", chans[0].icon)
        assertTrue(chans[0].tvArchive)
        assertEquals(3, chans[0].tvArchiveDuration)
    }

    @Test
    fun paginationGuardsAgainstRepeatingPagesAndMissingTotal() {
        val vodHits = AtomicInteger(0)
        val loopHits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"TK\"}}")
                    path.contains("type=itv") && path.contains("action=get_all_channels") -> MockResponse().setResponseCode(500)
                    path.contains("type=itv") && path.contains("action=get_ordered_list") && path.contains("p=1") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":3,\"max_page_items\":2,\"data\":[{\"id\":\"1\",\"name\":\"Ch1\",\"cmd\":\"ffrt http://localhost/1\"},{\"id\":\"2\",\"name\":\"Ch2\",\"cmd\":\"ffrt http://localhost/2\"}]}}")
                    path.contains("type=itv") && path.contains("action=get_ordered_list") && path.contains("p=2") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":3,\"max_page_items\":2,\"data\":[{\"id\":\"3\",\"name\":\"Ch3\",\"cmd\":\"ffrt http://localhost/3\"}]}}")
                    path.contains("type=vod") && path.contains("category=*") -> {
                        vodHits.incrementAndGet()
                        // Simulate buggy clone repeating the exact same page forever with inflated total_items!
                        MockResponse().setBody("{\"js\":{\"total_items\":9999,\"max_page_items\":2,\"data\":[{\"id\":\"50\",\"name\":\"LoopMovie\",\"cmd\":\"/media/50.mp4\"},{\"id\":\"51\",\"name\":\"LoopMovie2\",\"cmd\":\"/media/51.mp4\"}]}}")
                    }
                    path.contains("type=series") && path.contains("action=get_ordered_list") -> {
                        loopHits.incrementAndGet()
                        MockResponse().setBody("{\"js\":{\"data\":[]}}")
                    }
                    else -> MockResponse().setBody("{\"js\":{\"data\":[]}}")
                }
            }
        }

        val c = StalkerClient(baseUrl() + "/portal.php", "00:1A:79:00:00:01", retryDelayMs = 1L)
        c.login()
        val live = c.liveStreams(emptyList())
        assertEquals(listOf("1", "2", "3"), live.map { it.streamId })

        val vod = c.movieAndLegacySeriesItems(emptyList())
        assertEquals(listOf("50", "51"), vod.map { it.streamId })
        assertEquals("Duplicate-page guard must stop immediately on page 2", 2, vodHits.get())
    }

    @Test
    fun rejectedMacAndExpiredAccountFailCleanly() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"TK\"}}")
                    path.contains("action=get_profile") -> MockResponse().setBody("{\"js\":{\"blocked\":\"1\",\"msg\":\"Account blocked\"}}")
                    else -> MockResponse().setBody("{\"js\":{}}")
                }
            }
        }
        val c = StalkerClient(baseUrl() + "/portal.php", "00:1A:79:00:00:02", retryDelayMs = 1L)
        try {
            c.login()
            fail("Expected StalkerException for blocked account")
        } catch (e: StalkerException) {
            assertEquals(403, e.httpCode)
        }
    }

    @Test
    fun fullRepositorySyncSeriesQuirksCreateLinkAndParentalControl() = runBlocking {
        val createLinkCalls = ArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"SYNC_TOK\"}}")
                    path.contains("action=get_profile") -> MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"UTC\"}}")
                    path.contains("action=get_main_info") -> MockResponse().setBody("{\"js\":{\"end_date\":\"2035-01-01\"}}")
                    path.contains("type=itv") && path.contains("action=get_genres") ->
                        MockResponse().setBody("{\"js\":[{\"id\":\"10\",\"title\":\"News\"},{\"id\":\"99\",\"title\":\"XXX Adults\",\"censored\":1}]}")
                    path.contains("type=itv") && path.contains("action=get_all_channels") ->
                        MockResponse().setBody("{\"js\":{\"data\":[{\"id\":\"101\",\"name\":\"News 1\",\"tv_genre_id\":\"10\",\"cmd\":\"ffrt http://localhost/ch/101\",\"enable_tv_archive\":1},{\"id\":\"102\",\"name\":\"Secret Ch\",\"tv_genre_id\":\"99\",\"cmd\":\"ffrt http://localhost/ch/102\",\"censored\":1}]}}")
                    path.contains("type=vod") && path.contains("action=get_categories") ->
                        MockResponse().setBody("{\"js\":[{\"id\":\"20\",\"title\":\"Action\"}]}")
                    path.contains("type=vod") && path.contains("action=get_ordered_list") && path.contains("movie_id=301") && path.contains("season_id=0") ->
                        // Legacy Stalker 5.2 series with seasons + cmd:null episodes!
                        MockResponse().setBody("{\"js\":{\"data\":[{\"id\":\"501\",\"season_number\":\"1\",\"is_season\":true,\"name\":\"Season 1\",\"cmd\":\"/media/s1.mpg\"}]}}")
                    path.contains("type=vod") && path.contains("action=get_ordered_list") && path.contains("movie_id=301") && path.contains("season_id=501") ->
                        MockResponse().setBody("{\"js\":{\"data\":[{\"id\":\"601\",\"series_number\":\"1\",\"is_episode\":true,\"name\":\"S01E01 Pilot\",\"cmd\":null,\"duration\":\"45\"},{\"id\":\"602\",\"series_number\":\"2\",\"is_episode\":true,\"name\":\"S01E02 Second\",\"cmd\":null,\"duration\":\"50\"}]}}")
                    path.contains("type=vod") && path.contains("action=get_ordered_list") && path.contains("movie_id=302") ->
                        // Inline `series: [1, 2, 3]` array quirk!
                        MockResponse().setBody("{\"js\":{\"data\":[{\"id\":\"700\",\"name\":\"Mini Show\",\"cmd\":\"/media/mini.mpg\",\"series\":[1,2,3]}]}}")
                    path.contains("type=vod") && path.contains("action=get_ordered_list") && path.contains("movie_id=201") ->
                        MockResponse().setBody("{\"js\":{\"data\":[{\"id\":\"201\",\"name\":\"Action Film\",\"description\":\"Boom\",\"actors\":\"A, B\",\"director\":\"D\",\"genres_str\":\"Action\",\"year\":\"2025\",\"time\":\"120\",\"rating_imdb\":\"7.8\",\"cmd\":\"/media/201.mkv\"}]}}")
                    path.contains("type=vod") && path.contains("action=get_ordered_list") && path.contains("category=*") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":3,\"max_page_items\":14,\"data\":[{\"id\":\"201\",\"name\":\"Action Film\",\"category_id\":\"20\",\"cmd\":\"/media/201.mkv\",\"rating_imdb\":\"7.8\"},{\"id\":\"301\",\"name\":\"Legacy Show\",\"category_id\":\"20\",\"is_series\":1,\"cmd\":\"/media/s1.mpg\"},{\"id\":\"302\",\"name\":\"Inline Show\",\"category_id\":\"20\",\"series\":[1,2,3],\"cmd\":\"/media/mini.mpg\"}]}}")
                    path.contains("type=series") -> MockResponse().setBody("{\"js\":{\"data\":[]}}")
                    path.contains("action=create_link") -> {
                        createLinkCalls.add(path)
                        when {
                            path.contains("type=itv") -> MockResponse().setBody("{\"js\":{\"cmd\":\"ffmpeg http://cdn.example/live/101.m3u8?token=XYZ\"}}")
                            path.contains("type=tv_archive") -> MockResponse().setBody("{\"js\":{\"cmd\":\"http://cdn.example/archive/101.ts?t=1\"}}")
                            path.contains("series=2") -> MockResponse().setBody("{\"js\":{\"cmd\":\"http://cdn.example/ep/s1e2.mkv?t=2\"}}")
                            path.contains("series=3") -> MockResponse().setBody("{\"js\":{\"cmd\":\"http://cdn.example/mini/3.mp4?t=3\"}}")
                            else -> MockResponse().setBody("{\"js\":{\"cmd\":\"http://cdn.example/movie/201.mkv?t=M\"}}")
                        }
                    }
                    path.contains("action=get_short_epg") ->
                        MockResponse().setBody("{\"js\":{\"data\":[{\"name\":\"Evening News\",\"descr\":\"Headlines\",\"start_timestamp\":1767200000,\"stop_timestamp\":1767203600}]}}")
                    else -> MockResponse().setBody("{\"js\":[]}")
                }
            }
        }

        val repo = app.container.repo
        val db = app.container.db
        val prefs = app.container.prefs

        val profile = repo.loginStalker("My MAG", baseUrl() + "/portal.php", "00-1a-79-aa-bb-cc", serialNumber = "SN99").getOrThrow()
        assertEquals("stalker", profile.type)
        assertEquals("00:1A:79:AA:BB:CC", profile.username)

        val state = repo.sync(profile.id, includeEpg = false, skipAuth = true)
        assertTrue("Expected SyncState.Done, got $state", state is SyncState.Done)
        state as SyncState.Done
        assertEquals(2, state.live)
        assertEquals(1, state.movies)
        assertEquals(2, state.series) // Both legacy Stalker 5.2 VOD series!

        // Parental control automatically blocks censored category & channel!
        prefs.parentalEnabled = true
        prefs.restrictedCategories = emptySet()
        val blockedLive = ParentalFilter.blockedCategoryIds(db, profile.id, prefs, "live")
        assertTrue(blockedLive.contains("99"))
        assertTrue(ParentalFilter.isStreamIdBlocked(db, profile.id, prefs, "live", "102"))
        assertFalse(ParentalFilter.isStreamIdBlocked(db, profile.id, prefs, "live", "101"))

        // VOD info works
        val vodInfo = repo.downloadVodInfo(profile, "201")
        assertNotNull(vodInfo)
        assertEquals("Boom", vodInfo?.plot)
        assertEquals("7.8", vodInfo?.rating)

        // Live create_link strips `ffmpeg ` prefix
        val liveUrl = repo.resolvePlayUrl(profile, "live", "101")
        assertEquals("http://cdn.example/live/101.m3u8?token=XYZ", liveUrl)

        // Movie create_link works
        val movieUrl = repo.resolvePlayUrl(profile, "movie", "201")
        assertEquals("http://cdn.example/movie/201.mkv?t=M", movieUrl)

        // Legacy series with cmd:null resolves via parentCmd + series=2!
        val legacySeries = db.seriesDao().bySeriesId(profile.id, "301")!!
        val eps = repo.downloadSeriesInfo(profile, legacySeries)
        assertEquals(2, eps.size)
        assertEquals(2, eps[1].episode)
        val epUrl = repo.resolvePlayUrl(profile, "episode", eps[1].episodeId)
        assertEquals("http://cdn.example/ep/s1e2.mkv?t=2", epUrl)
        assertTrue(createLinkCalls.any { it.contains("series=2") && it.contains("type=vod") })

        // Inline series: [1, 2, 3] resolves episode 3!
        val inlineSeries = db.seriesDao().bySeriesId(profile.id, "302")!!
        val inlineEps = repo.downloadSeriesInfo(profile, inlineSeries)
        assertEquals(3, inlineEps.size)
        val inlineUrl = repo.resolvePlayUrl(profile, "episode", inlineEps[2].episodeId)
        assertEquals("http://cdn.example/mini/3.mp4?t=3", inlineUrl)

        // EPG & Catch-up
        val epg = repo.shortEpg(profile, "101")
        assertEquals(1, epg.size)
        assertEquals("Evening News", epg[0].title)
        val ch = db.liveDao().byStreamId(profile.id, "101")!!
        val catchup = repo.resolveCatchupUrl(profile, ch, 1767200000_000L, 60)
        assertEquals("http://cdn.example/archive/101.ts?t=1", catchup)
    }

    @Test
    fun loginActivityValidatesMacAndLocalSetupParsesStalker() {
        val payload = LocalSetupServer.parsePayload(
            mapOf(
                "mode" to "stalker",
                "name" to "Living Room",
                "portal_url" to "http://p.test/c/",
                "mac" to "00:1a:79:aa:bb:cc",
                "sn" to "SN1",
                "device_id" to "D1",
                "device_id2" to "D2",
                "signature" to "SIG1"
            )
        )
        assertTrue(payload is TransferPayload.Stalker)
        payload as TransferPayload.Stalker
        assertEquals("Living Room", payload.name)
        assertEquals("http://p.test/c/", payload.portalUrl)
        assertEquals("00:1a:79:aa:bb:cc", payload.macAddress)
        assertEquals("SN1", payload.serialNumber)
        assertEquals("D1", payload.deviceId)
        assertEquals("D2", payload.deviceId2)
        assertEquals("SIG1", payload.signature)
        assertNull(LocalSetupServer.parsePayload(mapOf("mode" to "stalker", "portal_url" to "http://p.test", "mac" to "")))

        app.container.prefs.activeProfileId = 0
        val activity = Robolectric.buildActivity(LoginActivity::class.java).setup().get()
        val tabs = activity.findViewById<RecyclerView>(R.id.tabs)
        waitFor { tabs.adapter != null && tabs.adapter!!.itemCount == 5 }
        tabs.findViewHolderForAdapterPosition(3)!!.itemView.performClick()
        idle()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.groupStalker).visibility)

        activity.findViewById<EditText>(R.id.stalkerUrl).setText("http://portal.invalid/c/")
        activity.findViewById<EditText>(R.id.stalkerMac).setText("NOT-A-MAC")
        activity.findViewById<View>(R.id.submitBtn).performClick()
        idle()
        val err = activity.findViewById<TextView>(R.id.errorText)
        assertEquals(View.VISIBLE, err.visibility)
        assertTrue(err.text.toString().contains("MAC", ignoreCase = true))
    }

    @Test
    fun truncatedGetAllChannelsFallsBackToPaginationAndModernSeriesWork() = runBlocking {
        val tk = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"T${tk.incrementAndGet()}\"}}")
                    path.contains("type=itv") && path.contains("action=get_all_channels") ->
                        // Truncated get_all_channels (1 item returned while total_items=3)
                        MockResponse().setBody("{\"js\":{\"total_items\":3,\"max_page_items\":14,\"data\":[{\"id\":\"1\",\"name\":\"Only1\",\"cmd\":\"ffrt http://localhost/1\"}]}}")
                    path.contains("type=itv") && path.contains("action=get_ordered_list") && path.contains("p=1") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":3,\"max_page_items\":2,\"data\":[{\"id\":\"1\",\"name\":\"C1\",\"cmd\":\"ffrt http://localhost/1\"},{\"id\":\"2\",\"name\":\"C2\",\"cmd\":\"ffrt http://localhost/2\"}]}}")
                    path.contains("type=itv") && path.contains("action=get_ordered_list") && path.contains("p=2") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":3,\"max_page_items\":2,\"data\":[{\"id\":\"3\",\"name\":\"C3\",\"cmd\":\"ffrt http://localhost/3\"}]}}")
                    path.contains("type=series") && path.contains("action=get_categories") ->
                        MockResponse().setBody("{\"js\":[{\"id\":\"5\",\"title\":\"Drama\"}]}")
                    path.contains("type=series") && path.contains("movie_id=900") && path.contains("season_id=0") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":2,\"data\":[{\"id\":\"s1\",\"season_number\":\"1\",\"is_season\":true,\"name\":\"Season 1\"},{\"id\":\"s2\",\"season_number\":\"2\",\"is_season\":true,\"name\":\"Season 2\"}]}}")
                    path.contains("type=series") && path.contains("movie_id=900") && path.contains("season_id=s1") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":1,\"data\":[{\"id\":\"e1\",\"series_number\":\"1\",\"is_episode\":true,\"name\":\"S1E1\",\"cmd\":\"/media/s1e1.mp4\"}]}}")
                    path.contains("type=series") && path.contains("movie_id=900") && path.contains("season_id=s2") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":1,\"data\":[{\"id\":\"e2\",\"series_number\":\"1\",\"is_episode\":true,\"name\":\"S2E1\",\"cmd\":\"/media/s2e1.mp4\"}]}}")
                    path.contains("type=series") && path.contains("action=create_link") -> {
                        // Force one auth refresh during playback resolution!
                        if (request.getHeader("Authorization") == "Bearer T1") MockResponse().setResponseCode(401)
                        else MockResponse().setBody("{\"js\":{\"cmd\":\"ffmpeg http://cdn.example/s2e1.mp4?fresh=1\"}}")
                    }
                    else -> MockResponse().setBody("{\"js\":{\"data\":[]}}")
                }
            }
        }
        val c = StalkerClient(baseUrl() + "/portal.php", "00:1A:79:12:34:56", retryDelayMs = 1L)
        c.login()
        val live = c.liveStreams(emptyList())
        assertEquals(listOf("1", "2", "3"), live.map { it.streamId })

        val eps = c.seriesEpisodes("900", "series:")
        assertEquals(2, eps.size)
        assertEquals(1, eps[0].season)
        assertEquals(2, eps[1].season)

        val playUrl = c.createLink("episode", eps[1].cmd)
        assertEquals("http://cdn.example/s2e1.mp4?fresh=1", playUrl)
    }

    @Test
    @Config(sdk = [33], qualifiers = "w1280dp-h720dp-land")
    fun loginLandscapeShowsStalkerTabCleanly() {
        app.container.prefs.activeProfileId = 0
        val activity = Robolectric.buildActivity(LoginActivity::class.java).setup().get()
        val tabs = activity.findViewById<RecyclerView>(R.id.tabs)
        waitFor { tabs.adapter != null && tabs.adapter!!.itemCount == 5 }
        tabs.findViewHolderForAdapterPosition(3)!!.itemView.performClick()
        idle()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.groupStalker).visibility)
        assertNotNull(activity.findViewById<View>(R.id.stalkerSn))
        assertNotNull(activity.findViewById<View>(R.id.stalkerDeviceId))
    }

    @Test
    fun realMinistra56QuirksWorkEndToEnd() {
        var sawDerivedMetrics = false
        var sawLinkFaultRetry = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") ->
                        MockResponse().setBody("{\"js\":{\"token\":\"REALTOK\",\"random\":\"rand999\",\"not_valid\":0}}")
                    path.contains("action=get_profile") -> {
                        sawDerivedMetrics = path.contains("device_id=") && !path.contains("device_id=&") &&
                            path.contains("rand999") && path.contains("hw_version_2=") && !path.contains("hw_version_2=&")
                        MockResponse().setBody("{\"js\":{\"id\":\"1\",\"status\":\"0\",\"blocked\":\"0\",\"mac\":\"00:1A:79:12:34:56\"}}")
                    }
                    path.contains("action=get_main_info") ->
                        MockResponse().setBody("{\"js\":{\"fname\":\"Test MAG\",\"phone\":\"2030-12-31\"}}")
                    path.contains("type=vod") && path.contains("action=get_ordered_list") ->
                        // Real Ministra 5.6 returns literal "video_name_format" + boolean false screenshot_uri!
                        MockResponse().setBody("{\"js\":{\"total_items\":\"1\",\"max_page_items\":14,\"data\":[{\"id\":\"10\",\"name\":\"video_name_format\",\"o_name\":\"Big Buck Bunny\",\"screenshot_uri\":false,\"cmd\":\"https://cdn.example/bbb.mp4\",\"category_id\":\"1\",\"rating_imdb\":6.5}]}}")
                    path.contains("type=itv") && path.contains("action=create_link") -> {
                        if (!path.contains("localhost%2Fch%2F1")) {
                            MockResponse().setBody("{\"js\":{\"id\":null,\"cmd\":\"\",\"error\":\"link_fault\"}}")
                        } else {
                            sawLinkFaultRetry = true
                            MockResponse().setBody("{\"js\":{\"id\":\"1\",\"cmd\":\"rtp rtp://239.1.1.1:1234\",\"error\":\"\"}}")
                        }
                    }
                    path.contains("action=get_short_epg") -> MockResponse().setBody("{\"js\":[]}")
                    path.contains("action=get_epg_info") ->
                        MockResponse().setBody("{\"js\":{\"data\":{\"1\":[{\"id\":\"1\",\"ch_id\":\"1\",\"name\":\"Blender Classics\",\"descr\":\"Marathon\",\"start_timestamp\":\"1798770446\",\"stop_timestamp\":\"1798774046\"}]}}}")
                    else -> MockResponse().setBody("{\"js\":false}")
                }
            }
        }

        val c = StalkerClient(baseUrl() + "/stalker_portal/server/load.php", "00:1A:79:12:34:56", retryDelayMs = 1L)
        val info = c.login()
        assertEquals("Active", info.status)
        assertTrue("get_profile must send derived device_id, hw_version_2, and metrics.random", sawDerivedMetrics)

        val vod = c.movieAndLegacySeriesItems(emptyList())
        assertEquals(1, vod.size)
        assertEquals("Big Buck Bunny", vod[0].name)
        assertEquals("", vod[0].icon)

        val liveUrl = c.createLink("live", "ffmpeg https://cdn.example/live.m3u8", streamId = "1")
        assertTrue("create_link must retry with ffrt http://localhost/ch/<id> after link_fault", sawLinkFaultRetry)
        assertEquals("rtp://239.1.1.1:1234", liveUrl)

        val epg = c.shortEpg("1", 5)
        assertEquals(1, epg.size)
        assertEquals("Blender Classics", epg[0].title)
    }

    @Test
    fun liveMinistraDockerIntegrationIfRunning() = runBlocking {
        // Optional live smoke check: only executes when the local Docker Ministra 5.6 portal is up.
        val probe = runCatching {
            val conn = java.net.URL("http://127.0.0.1:8080/stalker_portal/server/load.php?type=stb&action=handshake&JsHttpRequest=1-xml").openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 500
            conn.readTimeout = 1000
            conn.responseCode == 200
        }.getOrDefault(false)
        if (!probe) return@runBlocking

        val repo = app.container.repo
        val profile = repo.loginStalker("Docker Ministra", "http://127.0.0.1:8080/stalker_portal", "00:1A:79:12:34:56").getOrThrow()
        assertEquals("Active", profile.status)
        assertTrue(profile.serverUrl.endsWith("/stalker_portal/server/load.php"))

        val state = repo.sync(profile.id, includeEpg = false, skipAuth = true) as SyncState.Done
        assertTrue("Expected >= 4 live channels from Docker Ministra, got ${state.live}", state.live >= 4)
        assertTrue("Expected >= 2 movies from Docker Ministra, got ${state.movies}", state.movies >= 2)

        val movies = app.container.db.movieDao().streams(profile.id, "")
        assertTrue("Expected Big Buck Bunny title instead of video_name_format: ${movies.map { it.name }}",
            movies.any { it.name.contains("Big Buck Bunny") } && movies.none { it.name == "video_name_format" })

        val vodUrl = repo.resolvePlayUrl(profile, "movie", "10")
        assertTrue("Unexpected VOD URL: $vodUrl", vodUrl?.contains("BigBuckBunny.mp4") == true)

        val liveUrl = repo.resolvePlayUrl(profile, "live", "1")
        assertTrue("Unexpected Live URL: $liveUrl", !liveUrl.isNullOrBlank())

        val epg = repo.shortEpg(profile, "1")
        assertTrue("Expected live EPG from get_epg_info fallback, got $epg", epg.any { it.title == "Blender Classics" })

        // Verify parental control flags the real Ministra censored channel/category!
        app.container.prefs.parentalEnabled = true
        assertTrue(ParentalFilter.isStreamIdBlocked(app.container.db, profile.id, app.container.prefs, "live", "4"))
        assertFalse(ParentalFilter.isStreamIdBlocked(app.container.db, profile.id, app.container.prefs, "live", "1"))
        println("LIVE_MINISTRA_OK live=${state.live} movies=${state.movies} vodUrl=$vodUrl liveUrl=$liveUrl epg=${epg.size}")
    }

    @Test
    fun streamHeadersPrehashRenewalAndWatchdogKeepAliveWork() {
        val prehashes = ArrayList<String>()
        val watchdogPaths = ArrayList<String>()
        val tokenSeq = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> {
                        val ph = path.substringAfter("prehash=", "").substringBefore('&')
                        prehashes.add(ph)
                        MockResponse().setBody("{\"js\":{\"token\":\"TOK_${tokenSeq.incrementAndGet()}\",\"random\":\"r1\"}}")
                    }
                    path.contains("action=get_profile") -> MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"Europe/Paris\"}}")
                    path.contains("action=get_main_info") -> MockResponse().setBody("{\"js\":{}}")
                    path.contains("type=watchdog") && path.contains("action=get_events") -> {
                        watchdogPaths.add(path)
                        MockResponse().setBody("{\"js\":{\"data\":{\"msgs\":0}}}")
                    }
                    else -> MockResponse().setBody("{\"js\":{}}")
                }
            }
        }

        val c = StalkerClient(baseUrl() + "/portal.php", "00:1A:79:10:20:30", retryDelayMs = 1L)
        c.login()
        val headers = c.streamHeaders()
        assertEquals("${baseUrl()}/c/", headers["Referer"])
        assertTrue(headers["Cookie"]?.contains("00%3A1A%3A79%3A10%3A20%3A30") == true)
        assertTrue(headers["Cookie"]?.contains("Europe%2FParis") == true)

        c.sendWatchdog(isLive = true)
        c.sendWatchdog(isLive = false)
        assertTrue(watchdogPaths.any { it.contains("cur_play_type=1") })
        assertTrue(watchdogPaths.any { it.contains("cur_play_type=2") })

        // Renewing handshake must send SHA-1("TOK_1") as prehash!
        c.handshake()
        val expectedSha1 = java.security.MessageDigest.getInstance("SHA-1")
            .digest("TOK_1".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals("0", prehashes[0])
        assertEquals(expectedSha1, prehashes[1])
    }

    @Test
    fun hybridDoAuthStbModelAndExternalVodSubtitlesWork() {
        val authed = java.util.concurrent.atomic.AtomicBoolean(false)
        var sawMag424Header = false
        var sawMag424Ua = false
        var sawDoAuth = false

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                if (request.getHeader("X-User-Agent")?.contains("MAG424") == true) sawMag424Header = true
                if (request.getHeader("User-Agent")?.contains("MAG424") == true) sawMag424Ua = true
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"HT\",\"random\":\"r\"}}")
                    path.contains("action=get_profile") -> {
                        if (!authed.get()) {
                            MockResponse().setBody("{\"js\":{\"status\":2,\"msg\":\"Authentication request\"}}")
                        } else {
                            MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"UTC\"}}")
                        }
                    }
                    path.contains("action=do_auth") -> {
                        sawDoAuth = path.contains("login=alice") && path.contains("password=pw123")
                        if (sawDoAuth) {
                            authed.set(true)
                            MockResponse().setBody("{\"js\":true}")
                        } else {
                            MockResponse().setBody("{\"js\":false}")
                        }
                    }
                    path.contains("action=get_main_info") -> MockResponse().setBody("{\"js\":{}}")
                    path.contains("type=vod") && path.contains("action=create_link") ->
                        MockResponse().setBody("{\"js\":{\"cmd\":\"http://cdn.example/m.mkv\",\"subtitles\":[{\"url\":\"/subs/fr.srt\",\"lang\":\"fr\",\"name\":\"French\"},\"http://cdn.example/en.vtt\"]}}")
                    else -> MockResponse().setBody("{\"js\":{}}")
                }
            }
        }

        // Without login/password on a status=2 hybrid portal -> clean 401 do_auth error.
        val noAuthClient = StalkerClient(baseUrl() + "/portal.php", "00:1A:79:AA:00:01", StalkerConfig(stbModel = "MAG424"), retryDelayMs = 1L)
        try {
            noAuthClient.login()
            fail("Expected 401 when portal requires do_auth")
        } catch (e: StalkerException) {
            assertEquals(401, e.httpCode)
            assertTrue(e.message?.contains("do_auth") == true)
        }

        // With login/password + MAG424 model -> succeeds and resolves external VOD subtitles!
        val c = StalkerClient(
            baseUrl() + "/portal.php",
            "00:1A:79:AA:00:01",
            StalkerConfig(stbModel = "MAG424", login = "alice", password = "pw123"),
            retryDelayMs = 1L
        )
        val info = c.login()
        assertEquals("Active", info.status)
        assertTrue(sawDoAuth)
        assertTrue(sawMag424Header)
        assertTrue(sawMag424Ua)
        assertTrue(info.userAgent.contains("MAG424"))

        val playLink = c.createPlayLink("movie", "/media/99.mkv", streamId = "99")
        assertEquals("http://cdn.example/m.mkv", playLink.url)
        assertEquals(2, playLink.subtitles.size)
        assertEquals("${baseUrl()}/subs/fr.srt", playLink.subtitles[0].url)
        assertEquals("fr", playLink.subtitles[0].language)
        assertEquals("French", playLink.subtitles[0].label)
        assertEquals("http://cdn.example/en.vtt", playLink.subtitles[1].url)

        // LocalSetupServer parses stb_model, portal_login, portal_password
        val payload = LocalSetupServer.parsePayload(
            mapOf(
                "mode" to "stalker",
                "portal_url" to "http://p.test/c/",
                "mac" to "00:1A:79:AA:00:01",
                "stb_model" to "MAG524",
                "portal_login" to "alice",
                "portal_password" to "pw123"
            )
        ) as TransferPayload.Stalker
        assertEquals("MAG524", payload.stbModel)
        assertEquals("alice", payload.portalLogin)
        assertEquals("pw123", payload.portalPassword)
    }

    @Test
    fun xuiEmptyStreamParamAndSeriesVodCreateLinkFallbackWork() {
        val seenCreateLinks = ArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"XUI_TOK\"}}")
                    path.contains("action=get_profile") -> MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"UTC\"}}")
                    path.contains("action=get_main_info") -> MockResponse().setBody("{\"js\":{}}")
                    path.contains("type=itv") && path.contains("action=create_link") -> {
                        seenCreateLinks.add(path)
                        if (path.contains("localhost%2Fch%2F777")) {
                            MockResponse().setBody("{\"js\":{\"id\":\"777\",\"cmd\":\"ffmpeg http://portal.example:80/play/live.php?mac=00:1A:79:11:22:33&stream=777&extension=ts&play_token=OK1\",\"error\":\"\"}}")
                        } else {
                            // XUI.one quirk: raw play/live.php cmd returns HTTP 200 with id=null & empty stream=
                            MockResponse().setBody("{\"js\":{\"id\":null,\"cmd\":\"ffmpeg http://portal.example:80/play/live.php?mac=00:1A:79:11:22:33&stream=&extension=ts&play_token=BAD\",\"error\":\"\"}}")
                        }
                    }
                    path.contains("type=series") && path.contains("action=create_link") -> {
                        seenCreateLinks.add(path)
                        // XUI.one returns an empty body on type=series&action=create_link!
                        MockResponse().setBody("")
                    }
                    path.contains("type=vod") && path.contains("action=create_link") -> {
                        seenCreateLinks.add(path)
                        MockResponse().setBody("{\"js\":{\"id\":\"9001\",\"cmd\":\"ffmpeg http://portal.example:80/play/movie.php?mac=00:1A:79:11:22:33&stream=9001.mkv&play_token=EP1&type=series\",\"error\":\"\"}}")
                    }
                    else -> MockResponse().setBody("{\"js\":{}}")
                }
            }
        }

        val c = StalkerClient(baseUrl() + "/c/server/load.php", "00:1A:79:11:22:33", retryDelayMs = 1L)
        c.login()

        // Broken raw play/live.php cmd -> must prefer ffrt http://localhost/ch/777 first and return valid stream=777!
        val liveUrl = c.createLink(
            "live",
            "ffmpeg http://portal.example:80/play/live.php?mac=00:1A:79:11:22:33&stream=777&extension=ts&play_token=OLD",
            streamId = "777"
        )
        assertEquals("http://portal.example:80/play/live.php?mac=00:1A:79:11:22:33&stream=777&extension=ts&play_token=OK1", liveUrl)
        assertTrue("First live attempt should use ffrt http://localhost/ch/777", seenCreateLinks.first().contains("localhost%2Fch%2F777"))

        // Also guard isBrokenPlayLink directly
        assertTrue(StalkerClient.isBrokenPlayLink("http://portal.example/play/live.php?mac=AA&stream=&extension=ts"))
        assertTrue(StalkerClient.isBrokenPlayLink("http://portal.example/play/live.php?stream="))
        assertFalse(StalkerClient.isBrokenPlayLink("http://portal.example/play/live.php?mac=AA&stream=777&extension=ts"))

        // Series episode with type=series must fall back to type=vod&action=create_link!
        val epDesc = StalkerClient.encodeEpisodeCmd(
            dev.openstream.tv.data.api.StalkerEpisodeDescriptor(
                type = "series",
                videoId = "500:500",
                seasonId = "500:1",
                episodeId = "500_1_2",
                seriesNumber = 2,
                parentCmd = "BASE64_CMD"
            )
        )
        val epUrl = c.createLink("episode", epDesc, streamId = "500_1_2")
        assertEquals("http://portal.example:80/play/movie.php?mac=00:1A:79:11:22:33&stream=9001.mkv&play_token=EP1&type=series", epUrl)
        assertTrue(seenCreateLinks.any { it.contains("type=vod") && it.contains("action=create_link") && it.contains("series=2") })
    }

    @Test
    fun largeCatalogFastSyncCapsPagesPersistsAllCategoriesAndLazyLoadsDeduped() = runBlocking {
        val vodAllPages = AtomicInteger(0)
        val vodCat3702Pages = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"BIG_TOK\"}}")
                    path.contains("action=get_profile") -> MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"UTC\"}}")
                    path.contains("action=get_main_info") -> MockResponse().setBody("{\"js\":{}}")
                    path.contains("type=itv") && path.contains("action=get_genres") ->
                        MockResponse().setBody("{\"js\":[{\"id\":\"1\",\"title\":\"General\"}]}")
                    path.contains("type=itv") && path.contains("action=get_all_channels") ->
                        MockResponse().setBody("{\"js\":{\"data\":[{\"id\":\"10\",\"name\":\"Ch 10\",\"tv_genre_id\":\"1\",\"cmd\":\"ffrt http://localhost/ch/10\"}]}}")
                    path.contains("type=vod") && path.contains("action=get_categories") ->
                        MockResponse().setBody("{\"js\":[{\"id\":\"100\",\"title\":\"New Releases\"},{\"id\":\"3702\",\"title\":\"Prime\"},{\"id\":\"999\",\"title\":\"XXX Adults\",\"censored\":1}]}")
                    path.contains("type=vod") && path.contains("search=matrix") ->
                        MockResponse().setBody("{\"js\":{\"total_items\":1,\"max_page_items\":14,\"data\":[{\"id\":\"777001\",\"name\":\"The Matrix\",\"category_id\":\"100\",\"cmd\":\"CMD_MATRIX\"}]}}")
                    path.contains("type=vod") && path.contains("category=3702") -> {
                        vodCat3702Pages.incrementAndGet()
                        val p = path.substringAfter("p=", "1").substringBefore('&').toIntOrNull() ?: 1
                        val items = (1..14).joinToString(",") { i ->
                            val id = 50000 + p * 100 + i
                            "{\"id\":\"$id\",\"name\":\"Prime Film $id\",\"category_id\":\"3702\",\"cmd\":\"CMD_$id\"}"
                        }
                        MockResponse().setBody("{\"js\":{\"total_items\":28,\"max_page_items\":14,\"data\":[$items]}}")
                    }
                    path.contains("type=vod") && path.contains("category=*") -> {
                        vodAllPages.incrementAndGet()
                        val p = path.substringAfter("p=", "1").substringBefore('&').toIntOrNull() ?: 1
                        val items = (1..14).joinToString(",") { i ->
                            val id = p * 100 + i
                            "{\"id\":\"$id\",\"name\":\"Movie $id\",\"category_id\":\"100\",\"cmd\":\"CMD_$id\"}"
                        }
                        MockResponse().setBody("{\"js\":{\"total_items\":175850,\"max_page_items\":14,\"data\":[$items]}}")
                    }
                    path.contains("type=series") && path.contains("action=get_categories") ->
                        MockResponse().setBody("{\"js\":[{\"id\":\"200\",\"title\":\"Drama\"},{\"id\":\"201\",\"title\":\"Sci-Fi\"}]}")
                    path.contains("type=series") && path.contains("category=*") -> {
                        val p = path.substringAfter("p=", "1").substringBefore('&').toIntOrNull() ?: 1
                        val items = (1..14).joinToString(",") { i ->
                            val id = 9000 + p * 100 + i
                            "{\"id\":\"$id\",\"name\":\"Show $id\",\"category_id\":\"200\",\"cmd\":\"SCMD_$id\"}"
                        }
                        MockResponse().setBody("{\"js\":{\"total_items\":49920,\"max_page_items\":14,\"data\":[$items]}}")
                    }
                    else -> MockResponse().setBody("{\"js\":{\"data\":[]}}")
                }
            }
        }

        val repo = app.container.repo
        val db = app.container.db
        val profile = repo.loginStalker("Huge Portal", baseUrl() + "/c/", "00:1A:79:22:33:44").getOrThrow()

        val state = repo.sync(profile.id, includeEpg = false, skipAuth = true) as SyncState.Done
        assertEquals("Initial sync must cap VOD pages at 3 (not 12561!)", 3, vodAllPages.get())
        assertEquals(1, state.live)
        assertEquals(42, state.movies)
        assertEquals(42, state.series)
        // ALL categories must already be persisted even for categories with 0 initial movies/series!
        assertEquals(3, db.movieDao().categories(profile.id).size)
        assertEquals(2, db.seriesDao().categories(profile.id).size)

        // Lazy load category 3702 page 1 -> caches 14 items; repeating page 1 must NOT create duplicates!
        val page1 = repo.fetchAndCacheStalkerPage(profile, "movie", "3702", page = 1)
        assertEquals(14, page1.rawCount)
        assertEquals(28, page1.totalItems)
        assertEquals(56, db.movieDao().count(profile.id))
        repo.fetchAndCacheStalkerPage(profile, "movie", "3702", page = 1)
        assertEquals("Repeat lazy fetch must deduplicate rows", 56, db.movieDao().count(profile.id))

        // Re-sync must NOT wipe lazily cached category 3702 movies!
        repo.sync(profile.id, includeEpg = false, skipAuth = true)
        assertEquals(56, db.movieDao().count(profile.id))

        // Server-side search finds and caches titles beyond the initial 42 synced movies!
        val hits = repo.searchAndCacheStalker(profile, "movie", "matrix")
        assertEquals(1, hits)
        assertNotNull(db.movieDao().byStreamId(profile.id, "777001"))
    }

    @Test
    fun syncEpgStreamsGetEpgInfoWithBomFilteringAndAuthRefresh() = runBlocking {
        val nowSec = System.currentTimeMillis() / 1000L
        val tk = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") ->
                        MockResponse().setBody("{\"js\":{\"token\":\"EPGTK_${tk.incrementAndGet()}\"}}")
                    path.contains("action=get_profile") ->
                        MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"Europe/Amsterdam\"}}")
                    path.contains("action=get_main_info") -> MockResponse().setBody("{\"js\":{}}")
                    path.contains("type=itv") && path.contains("action=get_genres") ->
                        MockResponse().setBody("{\"js\":[{\"id\":\"1\",\"title\":\"NL\"}]}")
                    path.contains("type=itv") && path.contains("action=get_all_channels") ->
                        MockResponse().setBody("{\"js\":{\"data\":[{\"id\":\"101\",\"name\":\"NPO 1\",\"tv_genre_id\":\"1\",\"cmd\":\"ffrt http://localhost/ch/101\"}]}}")
                    path.contains("type=itv") && path.contains("action=get_epg_info") -> {
                        if (request.getHeader("Authorization") == "Bearer EPGTK_1") {
                            MockResponse().setBody("Authorization failed.")
                        } else {
                            // Includes BOM, negative duration quirk, valid timestamps, and an unmatched channel 999.
                            MockResponse().setBody(
                                "\uFEFF{\"js\":{\"data\":{" +
                                    "\"101\":[{\"id\":\"1\",\"name\":\"NOS Journaal\",\"descr\":\"News\",\"duration\":-600,\"time\":\"2027-01-01 16:00:00\",\"time_to\":\"2027-01-01 16:10:00\",\"start_timestamp\":$nowSec,\"stop_timestamp\":${nowSec + 600}}]," +
                                    "\"999\":[{\"id\":\"2\",\"name\":\"Ignored\",\"start_timestamp\":$nowSec,\"stop_timestamp\":${nowSec + 600}}]" +
                                    "}}}"
                            )
                        }
                    }
                    else -> MockResponse().setBody("{\"js\":{\"data\":[]}}")
                }
            }
        }

        val repo = app.container.repo
        val db = app.container.db
        val profile = repo.loginStalker("EPG Test", baseUrl() + "/c/", "00:1A:79:44:55:66").getOrThrow()
        repo.sync(profile.id, includeEpg = false, skipAuth = true)
        assertEquals(0, db.epgDao().count(profile.id))

        val inserted = repo.syncEpg(profile)
        assertEquals(1, inserted)
        assertEquals(1, db.epgDao().count(profile.id))
        val items = db.epgDao().forChannel(profile.id, "101", 0L)
        assertEquals(1, items.size)
        assertEquals("NOS Journaal", items[0].title)
        assertEquals("News", items[0].desc)
        assertEquals(nowSec * 1000L, items[0].startUtc)
        assertEquals((nowSec + 600L) * 1000L, items[0].endUtc)
    }
}
