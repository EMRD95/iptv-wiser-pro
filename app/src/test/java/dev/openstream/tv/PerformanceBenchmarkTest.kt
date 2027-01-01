package dev.openstream.tv

import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.api.M3uParser
import dev.openstream.tv.data.api.StalkerClient
import dev.openstream.tv.data.api.XmltvParser
import dev.openstream.tv.data.api.XtreamJsonScanner
import dev.openstream.tv.data.db.ContinueWatchingEntity
import dev.openstream.tv.data.db.EpgEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.LiveCategoryEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.MovieCategoryEntity
import dev.openstream.tv.data.db.MovieStreamEntity
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.data.db.SeriesCategoryEntity
import dev.openstream.tv.data.db.SeriesStreamEntity
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Repeatable JVM / Robolectric micro-benchmark suite covering the app's core hot paths:
 * - Streaming parsers: M3U, XMLTV, Xtream JSON scanner, Stalker `get_epg_info`
 * - Room DB queries on realistic large catalogs (Parental Control OFF vs ON)
 * - Home Continue/Favorites batch filtering
 * - EPG window/channel lookups
 * - Stalker lazy category caching & deduplication
 *
 * Budgets give generous headroom (~5x-10x measured median) to avoid CI flakiness while immediately
 * catching O(N^2) loops, N+1 queries, missing SQLite indexes, or accidental full-DOM JSON parsing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PerformanceBenchmarkTest {

    private lateinit var app: OpenStreamApp
    private var server: MockWebServer? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        server?.shutdown()
        server = null
    }

    private fun measure(name: String, warmup: Int = 1, runs: Int = 5, budgetMs: Double, block: () -> Unit) {
        repeat(warmup) { block() }
        val samples = DoubleArray(runs)
        for (i in 0 until runs) {
            val t0 = System.nanoTime()
            block()
            samples[i] = (System.nanoTime() - t0) / 1_000_000.0
        }
        samples.sort()
        val median = samples[runs / 2]
        val max = samples[runs - 1]
        println(String.format(Locale.US, "BENCH %-44s median=%7.2f ms  max=%7.2f ms  budget=%7.0f ms", name, median, max, budgetMs))
        assertTrue(
            "Performance regression on '$name': median=${"%.2f".format(Locale.US, median)} ms exceeded budget=${budgetMs.toInt()} ms",
            median <= budgetMs
        )
    }

    // -----------------------------------------------------------------------
    // 1. Streaming parsers (M3U, XMLTV, Xtream JSON, Stalker EPG)
    // -----------------------------------------------------------------------

    @Test
    fun benchmarkStreamingParsers() {
        val m3uBytes = buildString(1_600_000) {
            append("#EXTM3U x-tvg-url=\"http://example.invalid/epg.xml\"\n")
            for (i in 1..10_000) {
                append("#EXTINF:-1 tvg-id=\"ch$i\" tvg-logo=\"http://img.invalid/$i.png\" group-title=\"Cat ${i % 40}\",Channel $i HD\n")
                append("http://stream.invalid/live/$i.ts\n")
            }
        }.toByteArray(StandardCharsets.UTF_8)

        measure("parse.m3u.10k", budgetMs = 400.0) {
            var count = 0
            M3uParser.parseStream(ByteArrayInputStream(m3uBytes)) { count++ }
            assertEquals(10_000, count)
        }

        val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val baseMs = System.currentTimeMillis()
        val allowedChannels = (1..500).map { "ch$it" }.toSet()
        val xmlBytes = buildString(2_800_000) {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><tv>")
            for (i in 0 until 15_000) {
                val ch = (i % 500) + 1
                val start = baseMs + (i / 500) * 3_600_000L
                val stop = start + 3_600_000L
                append("<programme start=\"${fmt.format(Date(start))}\" stop=\"${fmt.format(Date(stop))}\" channel=\"ch$ch\">")
                append("<title>Program $i</title><desc>Description for program $i</desc></programme>")
            }
            append("</tv>")
        }.toByteArray(StandardCharsets.UTF_8)

        measure("parse.xmltv.15k", budgetMs = 500.0) {
            var count = 0
            XmltvParser.parse(ByteArrayInputStream(xmlBytes), allowedChannels, baseMs - 86_400_000L, baseMs + 7 * 86_400_000L) {
                count++
            }
            assertEquals(15_000, count)
        }

        val xtreamBytes = buildString(2_400_000) {
            append('[')
            for (i in 1..10_000) {
                if (i > 1) append(',')
                append("{\"num\":$i,\"name\":\"Live Channel $i HD\",\"stream_id\":$i,\"stream_icon\":\"http://img.invalid/$i.png\",\"epg_channel_id\":\"ch$i\",\"category_id\":\"${i % 50}\",\"tv_archive\":${i % 2},\"tv_archive_duration\":3,\"added\":\"1700000000\",\"is_adult\":\"${if (i % 50 == 49) 1 else 0}\"}")
            }
            append(']')
        }.toByteArray(StandardCharsets.UTF_8)

        measure("parse.xtream_json_live.10k", budgetMs = 100.0) {
            val count = XtreamJsonScanner.scanLiveArray(ByteArrayInputStream(xtreamBytes)) { _, _, _, _, _, _, _, _, _, _ -> }
            assertEquals(10_000, count)
        }

        val nowSec = baseMs / 1000L
        val epgJson = buildString(2_200_000) {
            append("\uFEFF{\"js\":{\"data\":{")
            for (ch in 1..1_000) {
                if (ch > 1) append(',')
                append("\"$ch\":[")
                for (p in 0 until 10) {
                    if (p > 0) append(',')
                    val st = nowSec + p * 1800L
                    append("{\"id\":\"${ch}_$p\",\"name\":\"Show $ch-$p\",\"descr\":\"Desc $p\",\"duration\":-1800,\"start_timestamp\":$st,\"stop_timestamp\":${st + 1800}}")
                }
                append(']')
            }
            append("}}}")
        }
        val srv = MockWebServer()
        server = srv
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"BENCH_TOK\"}}")
                    path.contains("action=get_profile") -> MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"UTC\"}}")
                    path.contains("action=get_main_info") -> MockResponse().setBody("{\"js\":{}}")
                    path.contains("action=get_epg_info") -> MockResponse().setBody(epgJson)
                    else -> MockResponse().setBody("{\"js\":{}}")
                }
            }
        }
        srv.start()
        val client = StalkerClient(srv.url("/c/server/load.php").toString(), "00:1A:79:11:22:33", retryDelayMs = 1L)
        client.login()
        val epgChannels = (1..1_000).map { it.toString() }.toSet()

        measure("parse.stalker_epg_info.10k", budgetMs = 300.0) {
            var count = 0
            client.streamEpgInfo(
                periodHours = 12,
                allowedChannels = epgChannels,
                fromUtc = baseMs - 86_400_000L,
                toUtc = baseMs + 86_400_000L
            ) { count++ }
            assertEquals(10_000, count)
        }
    }

    // -----------------------------------------------------------------------
    // 2. Room DB + Parental Control + EPG queries on realistic large catalog
    // -----------------------------------------------------------------------

    @Test
    fun benchmarkDatabaseAndParentalQueries() = runBlocking {
        val db = app.container.db
        val prefs = app.container.prefs
        val profileId = db.profileDao().insert(
            ProfileEntity(name = "Bench", type = "xtream", serverUrl = "http://bench.invalid", status = "Active")
        )
        val now = System.currentTimeMillis()
        val restrictedCats = (45..49).map { it.toString() }.toSet()

        db.withTransaction {
            db.liveDao().insertCategories((0 until 50).map {
                LiveCategoryEntity(profileId = profileId, categoryId = "$it", name = "Live Cat $it", position = it, restricted = "$it" in restrictedCats)
            })
            db.liveDao().insertStreams((1..10_000).map { i ->
                val cat = (i % 50).toString()
                LiveStreamEntity(
                    profileId = profileId,
                    streamId = "l$i",
                    name = "Channel $i HD",
                    epgChannelId = if (i <= 500) "ch$i" else "",
                    categoryId = cat,
                    num = i,
                    url = "http://s.invalid/$i.ts",
                    isAdult = cat in restrictedCats,
                    position = i
                )
            })
            db.movieDao().insertCategories((0 until 50).map {
                MovieCategoryEntity(profileId = profileId, categoryId = "$it", name = "Movie Cat $it", position = it, restricted = "$it" in restrictedCats)
            })
            db.movieDao().insertStreams((1..10_000).map { i ->
                val cat = (i % 50).toString()
                MovieStreamEntity(
                    profileId = profileId,
                    streamId = "m$i",
                    name = "Film $i Title",
                    categoryId = cat,
                    rating = String.format(Locale.US, "%.1f", (i % 100) / 10.0),
                    added = (1_700_000_000L + i).toString(),
                    num = i,
                    isAdult = cat in restrictedCats
                )
            })
            db.seriesDao().insertCategories((0 until 40).map {
                SeriesCategoryEntity(profileId = profileId, categoryId = "$it", name = "Series Cat $it", position = it, restricted = it >= 36)
            })
            db.seriesDao().insertStreams((1..4_000).map { i ->
                val cat = (i % 40).toString()
                SeriesStreamEntity(
                    profileId = profileId,
                    seriesId = "s$i",
                    name = "Show $i Title",
                    categoryId = cat,
                    rating = String.format(Locale.US, "%.1f", (i % 100) / 10.0),
                    lastModified = (1_700_000_000L + i).toString(),
                    num = i,
                    isAdult = (i % 40) >= 36
                )
            })
            val epgBatch = ArrayList<EpgEntity>(10_000)
            for (i in 0 until 10_000) {
                val ch = "ch${(i % 500) + 1}"
                val slot = (i / 500) - 2
                val st = now + slot * 3_600_000L
                epgBatch.add(EpgEntity(profileId = profileId, channelId = ch, title = "Prog $i", startUtc = st, endUtc = st + 3_600_000L))
            }
            db.epgDao().insertAll(epgBatch)
            for (i in 1..60) {
                db.favoriteDao().insert(FavoriteEntity(profileId = profileId, kind = "movie", streamId = "m$i", name = "Film $i", categoryId = "${i % 50}"))
                db.continueDao().upsert(ContinueWatchingEntity(profileId = profileId, kind = "movie", streamId = "m${i + 60}", title = "Film ${i + 60}", categoryId = "${(i + 60) % 50}", positionMs = 120_000L, durationMs = 6_000_000L, updatedAt = now - i * 1000L))
            }
        }

        prefs.parentalEnabled = true
        prefs.restrictedCategories = restrictedCats.map { "live:$it" }.toSet() + restrictedCats.map { "movie:$it" }.toSet()
        val blockedLive = ParentalFilter.sqlBlockedArg(prefs, "live")
        val blockedMovie = ParentalFilter.sqlBlockedArg(prefs, "movie")
        val blockedSeries = ParentalFilter.sqlBlockedArg(prefs, "series")
        val favs = db.favoriteDao().list(profileId, "movie")
        val cont = db.continueDao().list(profileId, 60)

        measure("db.home.recent_movies.off", budgetMs = 25.0) {
            runBlocking { assertEquals(20, db.movieDao().recentAllNonAdult(profileId, 20).size) }
        }
        measure("db.home.recent_movies.parental_on", budgetMs = 25.0) {
            runBlocking { assertEquals(20, db.movieDao().recentAllExcludingCategories(profileId, 20, blockedMovie).size) }
        }
        measure("db.home.recent_series.parental_on", budgetMs = 25.0) {
            runBlocking { assertEquals(20, db.seriesDao().recentAllExcludingCategories(profileId, 20, blockedSeries).size) }
        }
        measure("db.live.category_counts.off", budgetMs = 30.0) {
            runBlocking { assertEquals(50, db.liveDao().categoryCounts(profileId).size) }
        }
        measure("db.live.category_counts.parental_on", budgetMs = 60.0) {
            runBlocking { assertEquals(45, db.liveDao().categoryCountsFiltered(profileId, blockedLive).size) }
        }
        measure("db.movie.page_by_added.parental_on", budgetMs = 30.0) {
            runBlocking { assertEquals(60, db.movieDao().pageByAddedFiltered(profileId, "10", 60, 0, blockedMovie).size) }
        }
        measure("db.movie.page_by_name.parental_on", budgetMs = 30.0) {
            runBlocking { assertEquals(60, db.movieDao().pageByNameFiltered(profileId, "10", 60, 0, blockedMovie).size) }
        }
        measure("db.movie.search.parental_on", budgetMs = 50.0) {
            runBlocking { assertTrue(db.movieDao().searchFiltered(profileId, "Film 10", blockedMovie).isNotEmpty()) }
        }
        measure("db.live.search.parental_on", budgetMs = 50.0) {
            runBlocking { assertTrue(db.liveDao().searchFiltered(profileId, "Channel 10", blockedLive).isNotEmpty()) }
        }
        measure("db.parental.filter_favorites.60", budgetMs = 25.0) {
            runBlocking { assertTrue(ParentalFilter.filterFavorites(db, profileId, prefs, favs).isNotEmpty()) }
        }
        measure("db.parental.filter_continue.60", budgetMs = 25.0) {
            runBlocking { assertTrue(ParentalFilter.filterContinue(db, profileId, prefs, cont).isNotEmpty()) }
        }
        measure("db.epg.window.6h", budgetMs = 60.0) {
            runBlocking { assertTrue(db.epgDao().window(profileId, now - 3_600_000L, now + 6 * 3_600_000L).isNotEmpty()) }
        }
        measure("db.epg.for_channel", budgetMs = 20.0) {
            runBlocking { assertTrue(db.epgDao().forChannel(profileId, "ch1", now - 3_600_000L).isNotEmpty()) }
        }
    }

    // -----------------------------------------------------------------------
    // 3. Stalker lazy page caching + deduplication under repeat loads
    // -----------------------------------------------------------------------

    @Test
    fun benchmarkStalkerLazyCategoryCaching() = runBlocking {
        val srv = MockWebServer()
        server = srv
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("{\"js\":{\"token\":\"STK_B\"}}")
                    path.contains("action=get_profile") -> MockResponse().setBody("{\"js\":{\"status\":0,\"blocked\":0,\"default_timezone\":\"UTC\"}}")
                    path.contains("action=get_main_info") -> MockResponse().setBody("{\"js\":{}}")
                    path.contains("type=vod") && path.contains("action=get_ordered_list") -> {
                        val p = path.substringAfter("p=", "1").substringBefore('&').toIntOrNull() ?: 1
                        val items = (1..14).joinToString(",") { i ->
                            val id = p * 100 + i
                            "{\"id\":\"$id\",\"name\":\"Lazy Film $id\",\"category_id\":\"3702\",\"cmd\":\"CMD_$id\"}"
                        }
                        MockResponse().setBody("{\"js\":{\"total_items\":1400,\"max_page_items\":14,\"data\":[$items]}}")
                    }
                    else -> MockResponse().setBody("{\"js\":{\"data\":[]}}")
                }
            }
        }
        srv.start()

        val repo = app.container.repo
        val db = app.container.db
        val profile = repo.loginStalker("Bench Stalker", srv.url("/c/").toString(), "00:1A:79:99:88:77").getOrThrow()
        db.movieDao().insertCategories(listOf(MovieCategoryEntity(profileId = profile.id, categoryId = "3702", name = "Prime", position = 0)))

        measure("stalker.lazy_fetch_and_cache.page14", budgetMs = 300.0) {
            runBlocking {
                val res = repo.fetchAndCacheStalkerPage(profile, "movie", "3702", page = 1)
                assertEquals(14, res.rawCount)
            }
        }
        assertEquals(14, db.movieDao().count(profile.id))

        measure("stalker.lazy_fetch_3_pages.dedupe", budgetMs = 800.0) {
            runBlocking {
                for (p in 1..3) repo.fetchAndCacheStalkerPage(profile, "movie", "3702", page = p)
            }
        }
        assertEquals(42, db.movieDao().count(profile.id))
    }
}
