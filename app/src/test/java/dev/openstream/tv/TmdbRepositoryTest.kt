package dev.openstream.tv

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.prefs.AppPrefs
import dev.openstream.tv.data.repo.TmdbRepository
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TmdbRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var db: AppDatabase
    private lateinit var prefs: AppPrefs
    private lateinit var repo: TmdbRepository
    private lateinit var context: Context

    private var searchCalls = 0
    private var detailCalls = 0
    private var searchBody = """{"page":1,"results":[{"id":603,"title":"The Matrix","original_title":"The Matrix","release_date":"1999-03-30","popularity":80.5,"poster_path":"/p.jpg","overview":"Neo","adult":false}]}"""
    private var detailsBody = """{"id":603,"title":"The Matrix","release_date":"1999-03-30","overview":"A hacker learns the truth.","runtime":136,"vote_average":8.2,"vote_count":24000,"poster_path":"/f89U3ADr1oiB1s9GkdPOEpXUk5H.jpg","backdrop_path":"/icmmSD4vTTDKOq2vvdulafOGw93.jpg","genres":[{"name":"Action"}],"credits":{"cast":[{"name":"Keanu Reeves"}],"crew":[{"name":"Lana Wachowski","job":"Director"}]},"videos":{"results":[{"site":"YouTube","type":"Trailer","key":"officialTrailer","official":true}]}}"""

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        prefs = AppPrefs(context)
        prefs.tmdbEnabled = true
        prefs.tmdbApiKey = ""
        prefs.tmdbKeyUrl = ""
        prefs.tmdbBaseUrl = ""
        prefs.tmdbLanguage = "en-US"
        prefs.tmdbKeyCached = ""
        prefs.tmdbKeyCachedAt = 0L
        repo = TmdbRepository(context, db, prefs)
        searchCalls = 0
        detailCalls = 0
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: ""
                return when {
                    path.startsWith("/3/search/movie") -> {
                        searchCalls++
                        MockResponse().setBody(searchBody)
                    }
                    path.startsWith("/3/movie/603") || path.startsWith("/3/tv/603") -> {
                        detailCalls++
                        MockResponse().setBody(detailsBody)
                    }
                    path.startsWith("/keys.json") -> MockResponse().setBody("""{"v":1,"key":"filekey123"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        prefs.tmdbBaseUrl = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() {
        server.shutdown()
        db.close()
    }

    @Test
    fun resolvesSearchesThenCaches() = runBlocking {
        val meta = repo.resolve("movie", "201", "The Matrix (1999)", null)
        assertNotNull(meta)
        meta!!
        assertEquals(603, meta.tmdbId)
        assertEquals("The Matrix", meta.title)
        assertEquals("Keanu Reeves", meta.cast.first())
        assertEquals("Lana Wachowski", meta.director)
        assertEquals("officialTrailer", meta.trailerKey)
        assertEquals(136, meta.runtime)
        assertEquals(1, searchCalls)
        assertEquals(1, detailCalls)

        // Cached: a second resolve must not hit the network again.
        val again = repo.resolve("movie", "201", "The Matrix (1999)", null)
        assertEquals(603, again!!.tmdbId)
        assertEquals(1, searchCalls)
        assertEquals(1, detailCalls)
    }

    @Test
    fun usesTmdbIdHintDirectly() = runBlocking {
        val meta = repo.resolve("movie", "202", "Whatever Local Title", "603")
        assertNotNull(meta)
        assertEquals(603, meta!!.tmdbId)
        assertEquals(0, searchCalls)
        assertEquals(1, detailCalls)
    }

    @Test
    fun cachesNegativeMatches() = runBlocking {
        searchBody = """{"page":1,"results":[]}"""
        val first = repo.resolve("movie", "300", "Some Unknown Film", null)
        assertNull(first)
        assertEquals(1, searchCalls)

        val second = repo.resolve("movie", "300", "Some Unknown Film", null)
        assertNull(second)
        assertEquals("negative result should be cached", 1, searchCalls)

        val cached = db.tmdbDao().get("meta:movie:300")
        assertNotNull(cached)
        assertTrue(cached!!.json.contains("\"tmdbId\":0"))
    }

    @Test
    fun readsKeyFileWhenNoApiKey() = runBlocking {
        prefs.tmdbKeyUrl = server.url("/keys.json").toString()
        prefs.tmdbBaseUrl = server.url("/").toString().trimEnd('/')
        val meta = repo.resolve("movie", "400", "The Matrix", null)
        assertNotNull(meta)
        // The credential from the key file must be used as api_key on TMDB-shaped calls.
        assertEquals("filekey123", prefs.tmdbKeyCached)
    }

    @Test
    fun disabledReturnsNullWithoutRequests() = runBlocking {
        prefs.tmdbEnabled = false
        assertNull(repo.resolve("movie", "500", "The Matrix", null))
        assertEquals(0, searchCalls)
        assertNull(tmdbResult())
    }

    private suspend fun tmdbResult(): Any? {
        return repo.test().getOrNull()
    }

    @Test
    fun reportsNotConfigured() = runBlocking {
        prefs.tmdbBaseUrl = "https://api.themoviedb.org"
        prefs.tmdbApiKey = ""
        prefs.tmdbKeyUrl = ""
        val res = repo.test()
        assertTrue(res.isFailure)
        assertEquals("not_configured", res.exceptionOrNull()?.message)
    }

    @Test
    fun testSucceedsAgainstProxy() = runBlocking {
        val res = repo.test()
        assertTrue(res.isSuccess)
        assertEquals("ok:1", res.getOrNull())
    }

    @Test
    fun clearCacheRemovesEntries() = runBlocking {
        repo.resolve("movie", "600", "The Matrix", null)
        assertNotNull(db.tmdbDao().get("meta:movie:600"))
        repo.clearCache()
        assertNull(db.tmdbDao().get("meta:movie:600"))
    }
}
