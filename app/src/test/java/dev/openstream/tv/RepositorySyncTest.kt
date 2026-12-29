package dev.openstream.tv

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.db.ContinueWatchingEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.prefs.AppPrefs
import dev.openstream.tv.data.repo.ContentRepository
import dev.openstream.tv.data.repo.SyncState
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RepositorySyncTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var prefs: AppPrefs
    private lateinit var repo: ContentRepository
    private lateinit var context: Context

    private fun xmltv(): String {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        val now = System.currentTimeMillis()
        val start = fmt.format(Date(now - 30 * 60_000L))
        val stop = fmt.format(Date(now + 90 * 60_000L))
        return """<?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <programme start="$start +0000" stop="$stop +0000" channel="sport1">
                <title>Live Match</title><desc>Commentary</desc>
              </programme>
              <programme start="$start +0000" stop="$stop +0000" channel="news24">
                <title>News Hour</title>
              </programme>
            </tv>"""
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        prefs = AppPrefs(context)
        prefs.epgUrlOverride = ""
        prefs.epgDaysPast = 3
        prefs.epgDaysFuture = 7
        repo = ContentRepository(context, db, prefs)
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val action = url.queryParameter("action") ?: ""
                val body: String = when {
                    url.encodedPath.startsWith("/player_api.php") -> when (action) {
                        "" -> """{"user_info":{"username":"user","password":"pass","message":"","auth":1,"status":"Active","exp_date":"1900000000","is_trial":"0","active_cons":"1","created_at":"1600000000","max_connections":"2","allowed_output_formats":["m3u8","ts"]},"server_info":{"url":"127.0.0.1","port":"${server.port}","https_port":"443","server_protocol":"http","timezone":"UTC"}}"""
                        "get_live_categories" -> """[{"category_id":"1","category_name":"Sports","parent_id":0},{"category_id":"2","category_name":"News","parent_id":0}]"""
                        "get_live_streams" -> """[{"num":1,"name":"Sport 1","stream_type":"live","stream_id":101,"stream_icon":"http://img/101.png","epg_channel_id":"sport1","added":"2024-01-01 10:00:00","category_id":"1","custom_sid":"","tv_archive":1,"direct_source":"","tv_archive_duration":7},{"num":2,"name":"News 24","stream_type":"live","stream_id":102,"stream_icon":"","epg_channel_id":"news24","added":"2024-01-01 10:00:00","category_id":"2","tv_archive":0,"tv_archive_duration":0},{"num":3,"name":"News HD","stream_type":"live","stream_id":103,"stream_icon":"","epg_channel_id":"news24hd","added":"2024-01-01 10:00:00","category_id":"2","tv_archive":0,"tv_archive_duration":0}]"""
                        "get_vod_categories" -> """[{"category_id":"10","category_name":"Action","parent_id":0}]"""
                        "get_vod_streams" -> """[{"num":1,"name":"Big Action","stream_type":"movie","stream_id":201,"stream_icon":"http://img/201.png","rating":"7.5","rating_5based":3.7,"added":"2024-01-01 10:00:00","category_id":"10","container_extension":"mp4","custom_sid":"","direct_source":""},{"num":2,"name":"Second Movie","stream_type":"movie","stream_id":202,"stream_icon":"","rating":"6.1","rating_5based":3,"added":"2024-02-01 10:00:00","category_id":"10","container_extension":"mkv"}]"""
                        "get_series_categories" -> """[{"category_id":"20","category_name":"Drama","parent_id":0}]"""
                        "get_series" -> """[{"num":1,"name":"My Show","series_id":301,"cover":"http://img/301.jpg","plot":"Plot here","cast":"A, B","director":"D","genre":"Drama","releaseDate":"2023-01-01","last_modified":"2024-01-01 10:00:00","rating":"8.1","rating_5based":4,"backdrop_path":["http://img/bd.jpg"],"youtube_trailer":"abc123","episode_run_time":"45","category_id":"20"}]"""
                        "get_series_info" -> """{"seasons":[{"season_number":1,"name":"Season 1","episode_count":2}],"info":{"plot":"Plot here","cast":"A, B","director":"D","genre":"Drama","releaseDate":"2023-01-01","rating":"8.1","episode_run_time":"45","backdrop_path":["http://img/bd.jpg"],"cover":"http://img/301.jpg"},"episodes":{"1":[{"id":"9001","episode_num":1,"title":"Pilot","container_extension":"mp4","info":{"duration_secs":2700,"plot":"First ep","rating":7.0},"movie_image":"http://img/9001.jpg"},{"id":"9002","episode_num":2,"title":"Second","container_extension":"mkv","info":{"duration_secs":2500,"plot":""},"movie_image":""}]}}"""
                        "get_vod_info" -> """{"info":{"plot":"Movie plot","cast":"X","director":"Y","genre":"Action","releasedate":"2020-05-01","duration":"01:45:00","rating":"7.5","youtube_trailer":"vid123"},"movie_data":{"stream_id":201,"name":"Big Action","container_extension":"mp4"}}"""
                        "get_short_epg" -> """{"epg_listings":[{"id":"1","title":"VGl0bGUgMQ==","description":"RGVzYw==","start":"2024-01-01 10:00:00","end":"2024-01-01 11:00:00","start_timestamp":"1704103200","stop_timestamp":"1704106800","channel_id":"sport1"}]}"""
                        "get_simple_data_table" -> """{"epg_listings":[{"id":"2","title":"QXJjaGl2ZQ==","description":"","start":"2024-01-01 08:00:00","end":"2024-01-01 09:00:00","start_timestamp":"1704096000","stop_timestamp":"1704099600","channel_id":"sport1","has_archive":1}]}"""
                        else -> return MockResponse().setResponseCode(404)
                    }
                    url.encodedPath.startsWith("/xmltv.php") -> xmltv()
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setResponseCode(200).setBody(body)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.port}"

    @Test
    fun loginAndSyncPopulateEverything() = runBlocking {
        val login = repo.loginXtream("Test account", baseUrl(), "user", "pass")
        assertTrue(login.isFailure || login.isSuccess)
        val profile = login.getOrThrow()
        assertEquals("Test account", profile.name)
        assertEquals("xtream", profile.type)
        assertEquals(baseUrl(), profile.serverUrl)
        assertTrue(profile.expDate > 0)
        assertEquals("Active", profile.status)
        assertEquals("UTC", profile.serverTimezone)

        val state = repo.sync(profile.id, includeEpg = true)
        assertTrue("sync state was $state", state is SyncState.Done)
        state as SyncState.Done
        assertEquals(3, state.live)
        assertEquals(2, state.movies)
        assertEquals(1, state.series)
        assertTrue("expected EPG rows, got ${state.epg}", state.epg >= 2)

        // Live
        assertEquals(3, db.liveDao().count(profile.id))
        assertEquals(2, db.liveDao().categories(profile.id).size)
        assertEquals(1, db.liveDao().streams(profile.id, "1").size)
        assertEquals(2, db.liveDao().streams(profile.id, "2").size)
        assertEquals("Sport 1", db.liveDao().byStreamId(profile.id, "101")?.name)
        assertTrue(db.liveDao().byStreamId(profile.id, "101")?.tvArchive == true)
        assertEquals(2, db.liveDao().search(profile.id, "News").size)

        // Movies
        assertEquals(2, db.movieDao().count(profile.id))
        assertEquals("mp4", db.movieDao().byStreamId(profile.id, "201")?.containerExtension)
        assertEquals("mkv", db.movieDao().byStreamId(profile.id, "202")?.containerExtension)
        assertEquals("Second Movie", db.movieDao().recentAll(profile.id, 1).first().name)
        assertEquals(setOf("Big Action", "Second Movie"), db.movieDao().recentAll(profile.id, 5).map { it.name }.toSet())

        // Series
        assertEquals(1, db.seriesDao().count(profile.id))
        val series = db.seriesDao().bySeriesId(profile.id, "301")
        assertNotNull(series)
        assertEquals("My Show", series!!.name)
        assertEquals("http://img/bd.jpg", series.backdrop)
        assertEquals("abc123", series.youtubeTrailer)

        // EPG
        val epg = db.epgDao().forChannel(profile.id, "sport1", 0L)
        assertEquals(1, epg.size)
        assertEquals("Live Match", epg[0].title)
        val now = System.currentTimeMillis()
        assertEquals("Live Match", db.epgDao().at(profile.id, "sport1", now)?.title)
        assertTrue(db.epgDao().count(profile.id) >= 2)

        // Short EPG (base64 decoding)
        val shortEpg = repo.shortEpg(profile, "101")
        assertEquals(1, shortEpg.size)
        assertEquals("Title 1", shortEpg[0].title)
        assertEquals("Desc", shortEpg[0].desc)

        // Catch-up table
        val catchup = repo.catchupPrograms(profile, "101")
        assertEquals(1, catchup.size)
        assertEquals("Archive", catchup[0].title)

        // VOD details
        val vod = repo.downloadVodInfo(profile, "201")
        assertNotNull(vod)
        assertEquals("Movie plot", vod!!.plot)
        assertEquals("01:45:00", vod.duration)
        assertEquals("vid123", vod.trailer)

        // Series episodes
        val episodes = repo.downloadSeriesInfo(profile, series)
        assertEquals(2, episodes.size)
        assertEquals("Pilot", episodes[0].title)
        assertEquals(2700, episodes[0].durationSecs)
        assertEquals("mkv", episodes[1].containerExtension)
        assertEquals(2, db.episodeDao().count(profile.id, "301"))
        val next = db.episodeDao().nextEpisode(profile.id, "301", 1, 1)
        assertEquals("9002", next?.episodeId)

        // Favorites
        db.favoriteDao().insert(FavoriteEntity(profileId = profile.id, kind = "live", streamId = "101", name = "Sport 1"))
        assertEquals(1, db.favoriteDao().isFavorite(profile.id, "live", "101"))
        assertEquals(listOf("101"), db.favoriteDao().ids(profile.id, "live"))
        db.favoriteDao().delete(profile.id, "live", "101")
        assertEquals(0, db.favoriteDao().isFavorite(profile.id, "live", "101"))

        // Continue watching
        db.continueDao().upsert(
            ContinueWatchingEntity(profileId = profile.id, kind = "movie", streamId = "201", title = "Big Action", positionMs = 120_000, durationMs = 5_400_000)
        )
        assertEquals(120_000L, db.continueDao().find(profile.id, "movie", "201")?.positionMs)

        // Channel history
        db.recentLiveDao().upsert(dev.openstream.tv.data.db.RecentLiveEntity(profileId = profile.id, streamId = "101", name = "Sport 1"))
        assertEquals(1, db.recentLiveDao().list(profile.id, 10).size)
    }

    @Test
    fun wrongCredentialsFail() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setBody("""{"user_info":{"auth":0,"message":"Invalid username or password"}}""")
        }
        val res = repo.loginXtream("bad", baseUrl(), "user", "wrong")
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull()?.message?.contains("Invalid") == true)
    }

    @Test
    fun m3uImportAndSync() = runBlocking {
        val playlist = """
            #EXTM3U
            #EXTINF:-1 tvg-id="c1" group-title="News",News One
            http://example.com/live/u/p/1.m3u8
            #EXTINF:-1 tvg-id="c2" group-title="Sports",Sport One
            http://example.com/live/u/p/2.m3u8
            #EXTINF:-1 group-title="Movies",A Movie
            http://example.com/movie/u/p/10.mp4
            #EXTINF:-1 group-title="Films",Another Show S01E01
            http://example.com/series/u/p/11.mp4
            #EXTINF:-1 group-title="Films",Another Show S01E02
            http://example.com/series/u/p/12.mp4
        """.trimIndent()
        val imported = repo.importM3uText("My playlist", playlist, "file:test.m3u")
        val profile = imported.getOrThrow()
        assertEquals("m3u", profile.type)

        val state = repo.sync(profile.id, includeEpg = true)
        assertTrue("state=$state", state is SyncState.Done)
        state as SyncState.Done
        assertEquals(2, state.live)
        assertEquals(1, state.movies)
        assertEquals(1, state.series)

        assertEquals(2, db.liveDao().count(profile.id))
        assertEquals("News One", db.liveDao().byStreamId(profile.id, "m3u:${"http://example.com/live/u/p/1.m3u8".hashCode()}")?.name)
        assertTrue(db.liveDao().byStreamId(profile.id, "m3u:${"http://example.com/live/u/p/1.m3u8".hashCode()}")!!.url.isNotBlank())

        assertEquals(1, db.movieDao().count(profile.id))
        assertEquals("mp4", db.movieDao().recentAll(profile.id, 1).first().containerExtension)

        val eps = db.episodeDao().list(profile.id, db.seriesDao().recentAll(profile.id, 1).first().seriesId)
        assertEquals(2, eps.size)
        assertTrue(eps.all { it.url.isNotBlank() })
        assertEquals(2, eps.maxOf { it.episode })
    }

    @Test
    fun m3uStreamingUrlSyncHandlesBatchesDuplicatesAndResync() = runBlocking {
        val sb = StringBuilder("#EXTM3U x-tvg-url=\"http://example.invalid/epg.xml\"\n")
        // 120 live channels (crosses two 50-row INSERT_BATCH_SIZE boundaries + 20-row tail flush)
        for (i in 1..120) {
            sb.append("#EXTINF:-1 tvg-id=\"c$i\" group-title=\"G${i % 4}\",Live $i\n")
            // Intentional duplicate URL for channels 5 and 6 to verify unique streamId dedup
            val u = if (i == 6) "http://example.com/live/5.ts" else "http://example.com/live/$i.ts"
            sb.append("$u\n")
        }
        // 53 movies (crosses 50-row batch boundary + 3-row tail flush)
        for (i in 1..53) {
            sb.append("#EXTINF:-1 group-title=\"Movies\",Movie $i\nhttp://example.com/movie/$i.mp4\n")
        }
        // 2 series episodes
        sb.append("#EXTINF:-1 group-title=\"Series\",Alpha S01E01\nhttp://example.com/series/a1.mkv\n")
        sb.append("#EXTINF:-1 group-title=\"Series\",Alpha S01E02\nhttp://example.com/series/a2.mkv\n")

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(sb.toString())
        }

        val profile = repo.importM3uUrl("Streamed M3U", baseUrl() + "/list.m3u").getOrThrow()
        assertEquals("http://example.invalid/epg.xml", profile.epgUrl)

        val first = repo.sync(profile.id, includeEpg = false) as SyncState.Done
        assertEquals(120, first.live)
        assertEquals(53, first.movies)
        assertEquals(1, first.series)
        assertEquals(120, db.liveDao().count(profile.id))
        assertEquals(53, db.movieDao().count(profile.id))
        assertEquals(1, db.seriesDao().count(profile.id))
        val dupId = "m3u:${"http://example.com/live/5.ts".hashCode()}"
        assertEquals("Live 5", db.liveDao().byStreamId(profile.id, dupId)?.name)
        assertEquals("Live 6", db.liveDao().byStreamId(profile.id, "${dupId}_5")?.name)
        val seriesId = db.seriesDao().recentAll(profile.id, 1).first().seriesId
        assertEquals(2, db.episodeDao().list(profile.id, seriesId).size)

        // Re-sync must not duplicate episodes or lose rows
        val second = repo.sync(profile.id, includeEpg = false) as SyncState.Done
        assertEquals(120, second.live)
        assertEquals(53, second.movies)
        assertEquals(1, second.series)
        assertEquals(2, db.episodeDao().list(profile.id, seriesId).size)
    }

    @Test
    fun deletingProfileClearsContent() = runBlocking {
        val profile = repo.loginXtream("temp", baseUrl(), "user", "pass").getOrThrow()
        repo.sync(profile.id, includeEpg = true)
        assertTrue(db.liveDao().count(profile.id) > 0)
        repo.deleteProfile(profile.id)
        assertEquals(0, db.liveDao().count(profile.id))
        assertEquals(0, db.movieDao().count(profile.id))
        assertEquals(0, db.seriesDao().count(profile.id))
        assertEquals(0, db.epgDao().count(profile.id))
        assertTrue(db.profileDao().all().isEmpty())
    }

    @Test
    fun loginFallsBackOn404UserAgentAndKeepsRealPassword() = runBlocking {
        prefs.userAgent = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ua = request.getHeader("User-Agent") ?: ""
                if (!ua.contains("Mozilla")) return MockResponse().setResponseCode(404)
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val action = url.queryParameter("action") ?: ""
                return when (action) {
                    "" -> MockResponse().setBody(
                        "\uFEFF" + """{"user_info":{"username":"masked_user","password":"***","auth":1,"status":"Active","exp_date":"1900000000","allowed_output_formats":["m3u8"]},"server_info":{"timezone":"UTC"}}"""
                    )
                    "get_live_categories" -> {
                        // Verify real credentials were preserved, NOT overwritten with "***".
                        assertEquals("realUser", url.queryParameter("username"))
                        assertEquals("realPass", url.queryParameter("password"))
                        MockResponse().setBody("""[{"category_id":"1","category_name":"News"}]""")
                    }
                    "get_live_streams" -> MockResponse().setBody(
                        """[{"num":1,"name":"Ch1","stream_id":1,"category_id":"1","epg_channel_id":""}]"""
                    )
                    else -> MockResponse().setBody("[]")
                }
            }
        }
        val profile = repo.loginXtream("Fallback UA", baseUrl(), "realUser", "realPass").getOrThrow()
        assertEquals("realUser", profile.username)
        assertEquals("realPass", profile.password)
        assertTrue("expected fallback UA saved, got ${profile.userAgent}", profile.userAgent.contains("Mozilla"))

        val state = repo.sync(profile.id, includeEpg = false, skipAuth = true)
        assertTrue("sync failed: $state", state is SyncState.Done)
        assertEquals(1, db.liveDao().count(profile.id))
    }

    @Test
    fun loginCapturesRedirectedBaseUrlAndSkipsDuplicateAuthOnSync() = runBlocking {
        var authCalls = 0
        val targetServer = MockWebServer()
        targetServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                if (!url.encodedPath.startsWith("/panel/player_api.php")) {
                    return MockResponse().setResponseCode(404)
                }
                val action = url.queryParameter("action") ?: ""
                return when (action) {
                    "" -> {
                        authCalls++
                        MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active"},"server_info":{"timezone":"UTC"}}""")
                    }
                    "get_live_categories" -> MockResponse().setBody("""[{"category_id":"1","category_name":"Cat"}]""")
                    "get_live_streams" -> MockResponse().setBody("""[{"num":1,"name":"Live1","stream_id":7,"category_id":"1"}]""")
                    else -> MockResponse().setBody("[]")
                }
            }
        }
        targetServer.start()
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val q = request.requestUrl?.encodedQuery?.let { "?$it" } ?: ""
                    return MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "http://127.0.0.1:${targetServer.port}/panel/player_api.php$q")
                }
            }
            val profile = repo.loginXtream("Redirected", baseUrl(), "u", "p").getOrThrow()
            assertEquals("http://127.0.0.1:${targetServer.port}/panel", profile.serverUrl)
            assertEquals(1, authCalls)

            val state = repo.sync(profile.id, includeEpg = false, skipAuth = true)
            assertTrue("sync failed: $state", state is SyncState.Done)
            assertEquals("skipAuth must prevent duplicate login call", 1, authCalls)
            assertEquals(1, db.liveDao().count(profile.id))
        } finally {
            targetServer.shutdown()
        }
    }

    @Test
    fun login404ReportsHttp404Code() = runBlocking {
        prefs.userAgent = "CustomTestUA/1.0"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(404)
        }
        val res = repo.loginXtream("Missing", baseUrl(), "u", "p")
        assertTrue(res.isFailure)
        val ex = res.exceptionOrNull() as? dev.openstream.tv.data.api.XtreamException
        assertNotNull("expected XtreamException, got ${res.exceptionOrNull()}", ex)
        assertEquals(404, ex!!.httpCode)
        prefs.userAgent = ""
    }

    @Test
    fun streamingSyncHandlesMultiBatchAndPreservesCacheOnNonArrayResponse() = runBlocking {
        val profile = repo.loginXtream("Big", baseUrl(), "user", "pass").getOrThrow()
        val bigMovies = buildString {
            append('\uFEFF') // UTF-8 BOM
            append('[')
            for (i in 1..2500) {
                if (i > 1) append(',')
                append("""{"num":$i,"name":"Film $i","stream_id":${1000 + i},"stream_icon":"","rating":"7.0","added":"1700000000","category_id":"10","container_extension":"mkv","is_adult":0}""")
            }
            append(']')
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val action = request.requestUrl?.queryParameter("action") ?: ""
                val body = when (action) {
                    "get_live_categories" -> """[{"category_id":"1","category_name":"Sports"}]"""
                    "get_live_streams" -> """[{"num":1,"name":"Live 1","stream_id":1,"category_id":"1","tv_archive":true,"is_adult":false}]"""
                    "get_vod_categories" -> """[{"category_id":"10","category_name":"Action"}]"""
                    "get_vod_streams" -> bigMovies
                    "get_series_categories" -> """[]"""
                    "get_series" -> """[]"""
                    else -> """[]"""
                }
                return MockResponse().setResponseCode(200).setBody(body)
            }
        }
        val state = repo.sync(profile.id, includeEpg = false, skipAuth = true)
        assertTrue("expected Done, got $state", state is SyncState.Done)
        state as SyncState.Done
        assertEquals(1, state.live)
        assertEquals(2500, state.movies)
        assertEquals(2500, db.movieDao().count(profile.id))

        // Corrupt HTML/error body on next sync must NOT wipe the already-cached 2,500 movies.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val action = request.requestUrl?.queryParameter("action") ?: ""
                val body = when (action) {
                    "get_live_categories" -> """[{"category_id":"1","category_name":"Sports"}]"""
                    "get_vod_categories" -> """[{"category_id":"10","category_name":"Action"}]"""
                    "get_series_categories" -> """[]"""
                    "get_live_streams", "get_vod_streams", "get_series" -> "<html>503 temporarily unavailable</html>"
                    else -> """[]"""
                }
                return MockResponse().setResponseCode(200).setBody(body)
            }
        }
        val state2 = repo.sync(profile.id, includeEpg = false, skipAuth = true)
        assertTrue("expected Done, got $state2", state2 is SyncState.Done)
        assertEquals("Existing movie cache must survive non-array response", 2500, db.movieDao().count(profile.id))
        assertEquals("Existing live cache must survive non-array response", 1, db.liveDao().count(profile.id))
    }

    @Test
    fun syncPreservesHiddenAndReorderedCategoriesAndBackupRoundTrips() = runBlocking {
        val profile = repo.loginXtream("CatPrefs", baseUrl(), "user", "pass").getOrThrow()
        repo.sync(profile.id, includeEpg = false, skipAuth = true)
        db.liveDao().setHidden(profile.id, "1", true)
        db.liveDao().setPosition(profile.id, "2", 0)
        db.liveDao().setPosition(profile.id, "1", 5)

        // Re-sync must keep the user's hidden flag and custom category ordering.
        repo.sync(profile.id, includeEpg = false, skipAuth = true)
        val cats = db.liveDao().categories(profile.id)
        val cat1 = cats.first { it.categoryId == "1" }
        val cat2 = cats.first { it.categoryId == "2" }
        assertTrue("hidden flag must persist across sync", cat1.hidden)
        assertEquals(5, cat1.position)
        assertEquals(0, cat2.position)

        // Settings + favorites JSON export/import must round-trip cleanly without credentials.
        prefs.bufferMs = 30_000
        prefs.subtitleSizeSp = 22
        prefs.playerMovies = "mpv"
        val favs = listOf(
            FavoriteEntity(profileId = profile.id, kind = "movie", streamId = "201", name = "Big Action", icon = "http://img/201.png", categoryId = "10")
        )
        val json = dev.openstream.tv.ui.common.SettingsBackup.exportJson(prefs, favs)
        assertTrue("backup must not contain password", !json.contains("pass"))
        prefs.bufferMs = 10_000
        prefs.subtitleSizeSp = 12
        val applied = dev.openstream.tv.ui.common.SettingsBackup.applySettings(json, prefs)
        val restoredFavs = dev.openstream.tv.ui.common.SettingsBackup.parseFavorites(json, profile.id)
        assertTrue(applied >= 15)
        assertEquals(30_000, prefs.bufferMs)
        assertEquals(22, prefs.subtitleSizeSp)
        assertEquals(1, restoredFavs.size)
        assertEquals("201", restoredFavs[0].streamId)
    }

    @Test
    fun liveEpgFilterMatchesProgramsAndFallsBackToEpgId() = runBlocking {
        val profile = repo.loginXtream("EpgFilter", baseUrl(), "user", "pass").getOrThrow()
        repo.sync(profile.id, includeEpg = false, skipAuth = true)
        // Mock server returns: 101 (epg="sport1"), 102 (epg="news24"), 103 (epg="news24hd")
        // Insert a 4th channel without any EPG id.
        db.liveDao().insertStreams(
            listOf(dev.openstream.tv.data.db.LiveStreamEntity(profileId = profile.id, streamId = "104", name = "No EPG", categoryId = "2", epgChannelId = ""))
        )
        assertEquals(4, dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profile.id, epgOnly = false))
        // Before XMLTV is synced, epgOnly falls back to non-blank epgChannelId -> 3 channels.
        assertEquals(3, dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profile.id, epgOnly = true))

        // Sync XMLTV (only sport1 & news24 have program rows, NOT news24hd or 104).
        repo.syncEpg(profile)
        assertEquals(2, dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profile.id, epgOnly = true))
        val catCounts = dev.openstream.tv.ui.live.LiveEpgFilter.categoryCounts(db, profile.id, epgOnly = true).associate { it.categoryId to it.cnt }
        assertEquals(1, catCounts["1"])
        assertEquals(1, catCounts["2"])
        val off0 = dev.openstream.tv.ui.live.LiveEpgFilter.streamAtOffset(db, profile.id, 0, epgOnly = true)
        val off1 = dev.openstream.tv.ui.live.LiveEpgFilter.streamAtOffset(db, profile.id, 1, epgOnly = true)
        assertNotNull(off0)
        assertNotNull(off1)
        assertTrue(setOf(off0!!.streamId, off1!!.streamId) == setOf("101", "102"))
        val rnd = dev.openstream.tv.ui.live.LiveEpgFilter.randomStream(db, profile.id, epgOnly = true)
        assertNotNull(rnd)
        assertTrue(rnd!!.streamId in setOf("101", "102"))
    }
}
