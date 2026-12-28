package dev.openstream.tv

import dev.openstream.tv.data.api.TmdbClient
import dev.openstream.tv.data.api.TmdbImages
import dev.openstream.tv.data.api.TmdbMatcher
import dev.openstream.tv.data.api.TmdbMeta
import dev.openstream.tv.data.api.TmdbSearchResult
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TmdbTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // -- matching ------------------------------------------------------------

    @Test
    fun normalizesTitles() {
        assertEquals("the matrix", TmdbMatcher.normalizeTitle("The Matrix (1999) [1080p] BluRay x264"))
        assertEquals("amelie", TmdbMatcher.normalizeTitle("Amélie"))
        assertEquals("movie name", TmdbMatcher.normalizeTitle("Movie.Name.2020.WEB-DL"))
        assertEquals("spider man no way home", TmdbMatcher.normalizeTitle("Spider-Man: No Way Home"))
        assertEquals("dune", TmdbMatcher.normalizeTitle("Dune 2021 2160p HDR"))
        assertEquals("", TmdbMatcher.normalizeTitle("   "))
        assertEquals("le fabuleux destin", TmdbMatcher.normalizeTitle("Le Fabuleux Destin (Extended Edition)"))
    }

    @Test
    fun extractsYears() {
        assertEquals(2021, TmdbMatcher.extractYear("Movie (2021)"))
        assertEquals(2021, TmdbMatcher.extractYear("Movie 2021"))
        assertEquals(2021, TmdbMatcher.extractYear("Movie [2021] 1080p"))
        assertNull(TmdbMatcher.extractYear("Movie"))
        assertNull(TmdbMatcher.extractYear("Movie 123"))
    }

    @Test
    fun scoresCandidates() {
        val exact = TmdbMatcher.score("The Matrix", 1999, "The Matrix", "The Matrix", 1999)
        assertEquals(1.0, exact, 0.001)
        val yearMismatch = TmdbMatcher.score("The Matrix", 2020, "The Matrix", "The Matrix", 1999)
        assertTrue("wrong year should lower the score", yearMismatch < exact)
        val contains = TmdbMatcher.score("Matrix", null, "The Matrix", "The Matrix", 1999)
        assertTrue(contains > 0.5)
        val unrelated = TmdbMatcher.score("Totally Different", null, "The Matrix", "The Matrix", 1999)
        assertTrue(unrelated < 0.2)
    }

    @Test
    fun picksBestCandidate() {
        val results = listOf(
            TmdbSearchResult(1, "The Matrix Reloaded", "The Matrix Reloaded", 2003, 50.0, null, ""),
            TmdbSearchResult(2, "The Matrix", "The Matrix", 1999, 80.0, "/matrix.jpg", "Neo"),
            TmdbSearchResult(3, "Matrix", "Matrix", 1993, 1.0, null, "")
        )
        val best = TmdbMatcher.best(results, "The Matrix (1999)", 1999)
        assertNotNull(best)
        assertEquals(2, best!!.id)

        val localizedOriginal = listOf(
            TmdbSearchResult(10, "Le Dîner de Cons", "Le dîner de cons", 1998, 5.0, null, "")
        )
        assertEquals(10, TmdbMatcher.best(localizedOriginal, "Le Diner de Cons", 1998)?.id)

        assertNull(TmdbMatcher.best(results, "Completely Unrelated Title", null))
    }

    // -- parsing -------------------------------------------------------------

    private val movieJson = """
        {
          "id": 603,
          "title": "The Matrix",
          "release_date": "1999-03-30",
          "overview": "A hacker learns the truth.",
          "tagline": "Welcome to the Real World.",
          "runtime": 136,
          "vote_average": 8.2,
          "vote_count": 24000,
          "poster_path": "/f89U3ADr1oiB1s9GkdPOEpXUk5H.jpg",
          "backdrop_path": "/icmmSD4vTTDKOq2vvdulafOGw93.jpg",
          "imdb_id": "tt0133093",
          "genres": [{"id": 28, "name": "Action"}, {"id": 878, "name": "Science Fiction"}],
          "production_countries": [{"name": "United States of America"}],
          "credits": {
            "cast": [
              {"name": "Keanu Reeves"}, {"name": "Laurence Fishburne"}, {"name": "Carrie-Anne Moss"}
            ],
            "crew": [
              {"name": "Some Producer", "job": "Producer"},
              {"name": "Lana Wachowski", "job": "Director"}
            ]
          },
          "videos": {
            "results": [
              {"site": "YouTube", "type": "Teaser", "key": "teaser1", "official": true},
              {"site": "Vimeo", "type": "Trailer", "key": "vimeo1", "official": true},
              {"site": "YouTube", "type": "Trailer", "key": "unofficial", "official": false},
              {"site": "YouTube", "type": "Trailer", "key": "officialTrailer", "official": true}
            ]
          },
          "external_ids": {"imdb_id": "tt0133093"}
        }
    """.trimIndent()

    private val tvJson = """
        {
          "id": 1396,
          "name": "Breaking Bad",
          "first_air_date": "2008-01-20",
          "overview": "A chemistry teacher turns to crime.",
          "episode_run_time": [45, 47],
          "vote_average": 8.9,
          "vote_count": 12000,
          "poster_path": "/ggFHVNu6YYI5L9pCfOacjizRGt.jpg",
          "backdrop_path": "/tsRy63Mu5cu8etL1X7ZLyf7UP1M.jpg",
          "genres": [{"name": "Drama"}, {"name": "Crime"}],
          "credits": {"cast": [{"name": "Bryan Cranston"}], "crew": [{"name": "Vince Gilligan", "job": "Director"}]},
          "videos": {"results": []},
          "origin_country": ["US"]
        }
    """.trimIndent()

    @Test
    fun parsesMovieDetails() {
        val c = TmdbClient("http://localhost", "", "en-US")
        val meta = c.parseDetails(movieJson, isMovie = true)
        assertNotNull(meta)
        meta!!
        assertEquals(603, meta.tmdbId)
        assertEquals("The Matrix", meta.title)
        assertEquals(1999, meta.year)
        assertEquals("A hacker learns the truth.", meta.overview)
        assertEquals(listOf("Action", "Science Fiction"), meta.genres)
        assertEquals(listOf("Keanu Reeves", "Laurence Fishburne", "Carrie-Anne Moss"), meta.cast)
        assertEquals("Lana Wachowski", meta.director)
        assertEquals(136, meta.runtime)
        assertEquals(8.2, meta.rating, 0.01)
        assertEquals(24000, meta.votes)
        assertEquals("/f89U3ADr1oiB1s9GkdPOEpXUk5H.jpg", meta.posterPath)
        assertEquals("/icmmSD4vTTDKOq2vvdulafOGw93.jpg", meta.backdropPath)
        assertEquals("officialTrailer", meta.trailerKey)
        assertEquals("tt0133093", meta.imdbId)
        assertEquals("Welcome to the Real World.", meta.tagline)
        assertEquals("United States of America", meta.country)
    }

    @Test
    fun parsesTvDetails() {
        val c = TmdbClient("http://localhost", "", "en-US")
        val meta = c.parseDetails(tvJson, isMovie = false)
        assertNotNull(meta)
        meta!!
        assertEquals("Breaking Bad", meta.title)
        assertEquals(2008, meta.year)
        assertEquals(45, meta.runtime)
        assertEquals(listOf("Drama", "Crime"), meta.genres)
        assertEquals("Vince Gilligan", meta.director)
        assertEquals("US", meta.country)
        assertNull(meta.trailerKey)
    }

    @Test
    fun handlesBrokenPayloads() {
        val c = TmdbClient("http://localhost", "", "en-US")
        assertNull(c.parseDetails("not json", true))
        assertNull(c.parseDetails("{}", true))
        assertNull(c.parseDetails(null, true))
    }

    @Test
    fun metaJsonRoundTrip() {
        val meta = TmdbMeta(
            tmdbId = 42, title = "Test", year = 2020, overview = "Plot", genres = listOf("Drama"),
            cast = listOf("A", "B"), director = "D", runtime = 90, rating = 7.5, votes = 10,
            posterPath = "/p.jpg", backdropPath = "/b.jpg", trailerKey = "abc", imdbId = "tt1",
            tagline = "tag", country = "France"
        )
        val parsed = TmdbMeta.fromJson(meta.toJson())
        assertEquals(meta, parsed)
        val empty = TmdbMeta.fromJson(TmdbMeta().toJson())
        assertEquals(0, empty!!.tmdbId)
        assertNull(TmdbMeta.fromJson("garbage"))
    }

    @Test
    fun imageUrls() {
        assertEquals("https://image.tmdb.org/t/p/w342/abc.jpg", TmdbImages.poster("/abc.jpg"))
        assertEquals("https://image.tmdb.org/t/p/w1280/abc.jpg", TmdbImages.backdrop("/abc.jpg"))
        assertEquals("", TmdbImages.poster(null))
        assertEquals("", TmdbImages.backdrop(""))
    }

    // -- HTTP ----------------------------------------------------------------

    private val searchJson = """{"page":1,"results":[{"id":603,"title":"The Matrix","original_title":"The Matrix","release_date":"1999-03-30","popularity":80.5,"poster_path":"/p.jpg","overview":"Neo","adult":false}],"total_results":1}"""

    @Test
    fun sendsApiKeyAndParsesSearch() {
        server.enqueue(MockResponse().setBody(searchJson))
        val client = TmdbClient(server.url("/").toString(), "mykey123", "en-US")
        val results = client.searchMovie("The Matrix", 1999)
        assertNotNull(results)
        assertEquals(1, results!!.size)
        assertEquals(603, results[0].id)
        assertEquals(1999, results[0].year)
        val request = server.takeRequest()
        val url = request.requestUrl!!
        assertEquals("/3/search/movie", url.encodedPath)
        assertEquals("mykey123", url.queryParameter("api_key"))
        assertEquals("The Matrix", url.queryParameter("query"))
        assertEquals("1999", url.queryParameter("year"))
        assertEquals("en-US", url.queryParameter("language"))
        assertEquals("false", url.queryParameter("include_adult"))
    }

    @Test
    fun sendsBearerForV4Token() {
        server.enqueue(MockResponse().setBody(searchJson))
        val token = "eyJhbGciOiJIUzI1NiJ9.payload.signature"
        val client = TmdbClient(server.url("/").toString(), token, "fr-FR")
        client.searchTv("Breaking Bad", 2008)
        val request = server.takeRequest()
        assertEquals("Bearer $token", request.getHeader("Authorization"))
        assertNull(request.requestUrl!!.queryParameter("api_key"))
        assertEquals("2008", request.requestUrl!!.queryParameter("first_air_date_year"))
        assertEquals("fr-FR", request.requestUrl!!.queryParameter("language"))
    }

    @Test
    fun selfHostedProxyNeedsNoCredentials() {
        server.enqueue(MockResponse().setBody(searchJson))
        val client = TmdbClient(server.url("/").toString(), "", "en-US")
        val results = client.searchMovie("Matrix")
        assertEquals(1, results!!.size)
        val request = server.takeRequest()
        assertNull(request.requestUrl!!.queryParameter("api_key"))
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun detailsRequestUsesAppendToResponse() {
        server.enqueue(MockResponse().setBody(movieJson))
        val client = TmdbClient(server.url("/").toString(), "k", "de-DE")
        val meta = client.movieDetails(603)
        assertNotNull(meta)
        val url = server.takeRequest().requestUrl!!
        assertEquals("/3/movie/603", url.encodedPath)
        assertTrue(url.queryParameter("append_to_response")!!.contains("credits"))
        assertTrue(url.queryParameter("append_to_response")!!.contains("videos"))
        assertEquals("de,en,null", url.queryParameter("include_image_language"))
    }

    @Test
    fun returnsNullOnHttpError() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"status_message":"Invalid API key"}"""))
        val client = TmdbClient(server.url("/").toString(), "bad", "en-US")
        assertNull(client.searchMovie("Matrix"))
    }

    @Test
    fun pingCountsResults() {
        server.enqueue(MockResponse().setBody(searchJson))
        val client = TmdbClient(server.url("/").toString(), "k", "en-US")
        assertEquals(1, client.ping())
    }
}
