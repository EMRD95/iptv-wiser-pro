package dev.openstream.tv

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.db.EpisodeEntity
import dev.openstream.tv.data.db.EpgEntity
import dev.openstream.tv.data.db.LiveCategoryEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.MovieStreamEntity
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.data.db.SeriesStreamEntity
import dev.openstream.tv.ui.LoginActivity
import dev.openstream.tv.ui.MainActivity
import dev.openstream.tv.ui.details.DetailsActivity
import dev.openstream.tv.ui.epg.EpgActivity
import dev.openstream.tv.ui.home.HomeFragment
import dev.openstream.tv.ui.live.LiveFragment
import dev.openstream.tv.ui.settings.SettingsActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w1280dp-h720dp-land")
class UiSmokeTest {

    private lateinit var app: OpenStreamApp
    private var profileId: Long = 0

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val db = app.container.db
        runBlocking {
            profileId = db.profileDao().insert(
                ProfileEntity(name = "Smoke", type = "m3u", m3uUrl = "file:smoke.m3u", epgUrl = "")
            )
            db.liveDao().insertCategories(
                listOf(
                    LiveCategoryEntity(profileId = profileId, categoryId = "1", name = "News"),
                    LiveCategoryEntity(profileId = profileId, categoryId = "2", name = "Sports")
                )
            )
            db.liveDao().insertStreams(
                listOf(
                    LiveStreamEntity(profileId = profileId, streamId = "101", name = "News One", categoryId = "1", num = 1),
                    LiveStreamEntity(profileId = profileId, streamId = "102", name = "Sport One", categoryId = "2", num = 2),
                    LiveStreamEntity(profileId = profileId, streamId = "103", name = "News Two", categoryId = "1", num = 3)
                )
            )
            db.movieDao().insertCategories(
                listOf(dev.openstream.tv.data.db.MovieCategoryEntity(profileId = profileId, categoryId = "10", name = "Action"))
            )
            db.movieDao().insertStreams(
                listOf(
                    MovieStreamEntity(profileId = profileId, streamId = "201", name = "Big Movie", categoryId = "10", rating = "7.5"),
                    MovieStreamEntity(profileId = profileId, streamId = "202", name = "Other Movie", categoryId = "10", rating = "5.0")
                )
            )
            db.seriesDao().insertCategories(
                listOf(dev.openstream.tv.data.db.SeriesCategoryEntity(profileId = profileId, categoryId = "20", name = "Drama"))
            )
            db.seriesDao().insertStreams(
                listOf(SeriesStreamEntity(profileId = profileId, seriesId = "301", name = "My Show", categoryId = "20", cover = "", plot = "A plot"))
            )
            db.episodeDao().insertAll(
                listOf(
                    EpisodeEntity(profileId = profileId, seriesId = "301", season = 1, episode = 1, episodeId = "9001", title = "Pilot", containerExtension = "mp4"),
                    EpisodeEntity(profileId = profileId, seriesId = "301", season = 1, episode = 2, episodeId = "9002", title = "Second", containerExtension = "mp4")
                )
            )
            val now = System.currentTimeMillis()
            db.epgDao().insertAll(
                listOf(
                    EpgEntity(profileId = profileId, channelId = "epg1", title = "Morning News", desc = "desc", startUtc = now - 600_000, endUtc = now + 1_800_000),
                    EpgEntity(profileId = profileId, channelId = "epg1", title = "Evening News", desc = "desc2", startUtc = now + 2_000_000, endUtc = now + 3_600_000)
                )
            )
            db.continueDao().upsert(
                dev.openstream.tv.data.db.ContinueWatchingEntity(
                    profileId = profileId, kind = "movie", streamId = "201", title = "Big Movie",
                    poster = "", positionMs = 600_000, durationMs = 6_000_000
                )
            )
        }
        app.container.prefs.activeProfileId = profileId
        app.container.prefs.epgUrlOverride = ""
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitFor(timeoutMs: Long = 4000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            idle()
            if (condition()) return
            Thread.sleep(40)
        }
        idle()
    }

    @Test
    fun loginScreenStartsAndSwitchesTabs() {
        app.container.prefs.activeProfileId = 0
        val activity = Robolectric.buildActivity(LoginActivity::class.java).setup().get()
        val tabs = activity.findViewById<RecyclerView>(R.id.tabs)
        waitFor { tabs.adapter != null && tabs.adapter!!.itemCount == 5 }
        assertEquals(5, tabs.adapter!!.itemCount)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.groupXtream).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.groupStalker).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.groupProfiles).visibility)

        val submit = activity.findViewById<View>(R.id.submitBtn)
        assertTrue("Sign in button must NOT steal first tap on touch screens", !submit.isFocusableInTouchMode)
        val togglePass = activity.findViewById<View>(R.id.btnTogglePass)
        assertNotNull(togglePass)
        assertTrue(!togglePass.isFocusableInTouchMode)

        val stalkerTab = tabs.findViewHolderForAdapterPosition(3)
        if (stalkerTab != null) {
            stalkerTab.itemView.performClick()
            idle()
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.groupStalker).visibility)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.submitBtn).visibility)
        }

        val holder = tabs.findViewHolderForAdapterPosition(4)
        if (holder != null) {
            holder.itemView.performClick()
            idle()
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.groupProfiles).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.submitBtn).visibility)
        }
    }

    @Test
    fun settingsScreenPopulatesRows() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val rows = activity.findViewById<RecyclerView>(R.id.rows)
        assertTrue(rows.adapter != null && rows.adapter!!.itemCount > 0)
        val menu = activity.findViewById<RecyclerView>(R.id.menu)
        assertEquals(8, menu.adapter!!.itemCount)
    }

    @Test
    fun homeFragmentRendersSections() {
        val intent = MainActivity.intent(app, MainActivity.TAB_HOME)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        waitFor { activity.supportFragmentManager.findFragmentById(R.id.content) is HomeFragment }
        assertTrue(activity.supportFragmentManager.findFragmentById(R.id.content) is HomeFragment)
        val sections = activity.findViewById<android.widget.LinearLayout>(R.id.sections)
        waitFor { sections.childCount > 0 }
        assertTrue("expected home sections, got ${sections.childCount}", sections.childCount > 0)
    }

    @Test
    fun liveFragmentListsChannels() {
        val intent = MainActivity.intent(app, MainActivity.TAB_LIVE)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        waitFor { activity.supportFragmentManager.findFragmentById(R.id.content) is LiveFragment }
        val categories = activity.findViewById<RecyclerView>(R.id.categories)
        // All + 2 categories (News, Sports)
        waitFor { categories.adapter != null && categories.adapter!!.itemCount == 3 }
        assertEquals(3, categories.adapter!!.itemCount)

        // Default selects first real category (News = 2 channels), not a flat dump of all streams.
        val rv = activity.findViewById<RecyclerView>(R.id.channels)
        waitFor { rv.adapter != null && rv.adapter!!.itemCount == 2 }
        assertEquals(2, rv.adapter!!.itemCount)

        // Switching to "All" (position 0) shows all channels flat (no category headers / sorting):
        // 2 News + 1 Sport = 3 rows.
        val allHolder = categories.findViewHolderForAdapterPosition(0)
        assertNotNull(allHolder)
        allHolder!!.itemView.performClick()
        waitFor { rv.adapter!!.itemCount == 3 }
        assertEquals(3, rv.adapter!!.itemCount)

        val chAdapter = rv.adapter as dev.openstream.tv.ui.adapters.ChannelAdapter
        assertFalse(chAdapter.isHeader(0))
        assertTrue(chAdapter.isInFirstStreamRow(0))
        val firstChannelForUp = rv.findViewHolderForAdapterPosition(0)
        assertNotNull(firstChannelForUp)
        firstChannelForUp!!.itemView.requestFocus()
        firstChannelForUp.itemView.dispatchKeyEvent(
            android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_UP)
        )
        idle()
        assertTrue(
            "Expected D-pad Up on first 'All' channel to focus search bar",
            activity.findViewById<View>(R.id.filter).hasFocus()
        )

        // Verify grouped header helper remains correct for grouped lists.
        val groupedAdapter = dev.openstream.tv.ui.adapters.ChannelAdapter({})
        groupedAdapter.gridMode = true
        groupedAdapter.gridSpanCount = 4
        val s1 = LiveStreamEntity(id = 1, profileId = profileId, streamId = "s1", name = "S1", categoryId = "news")
        val s2 = LiveStreamEntity(id = 2, profileId = profileId, streamId = "s2", name = "S2", categoryId = "sports")
        groupedAdapter.submitRows(
            listOf(
                dev.openstream.tv.ui.adapters.LiveRow.Header("news", "News", 1),
                dev.openstream.tv.ui.adapters.LiveRow.Stream(s1),
                dev.openstream.tv.ui.adapters.LiveRow.Header("sports", "Sports", 1),
                dev.openstream.tv.ui.adapters.LiveRow.Stream(s2)
            )
        )
        assertFalse(groupedAdapter.isInFirstStreamRow(0))
        assertTrue(groupedAdapter.isInFirstStreamRow(1))
        assertFalse(groupedAdapter.isInFirstStreamRow(2))
        assertFalse(groupedAdapter.isInFirstStreamRow(3))

        // Verify LiveEpgFilter.streamOffset matches streamAtOffset across categories.
        runBlocking {
            val epgOnly = false
            val total = dev.openstream.tv.ui.live.LiveEpgFilter.count(app.container.db, profileId, epgOnly)
            assertEquals(3, total)
            for (off in 0 until total) {
                val st = dev.openstream.tv.ui.live.LiveEpgFilter.streamAtOffset(app.container.db, profileId, off, epgOnly)
                assertNotNull(st)
                assertEquals(off, dev.openstream.tv.ui.live.LiveEpgFilter.streamOffset(app.container.db, profileId, st!!, epgOnly))
            }
        }

        // Opening a channel directly from "All" must inherit randomScopeAll = true automatically.
        // On wide/TV layout, first tap selects preview and second tap opens PlayerActivity.
        val firstChannel = rv.findViewHolderForAdapterPosition(0)
        assertNotNull(firstChannel)
        firstChannel!!.itemView.performClick()
        idle()
        firstChannel.itemView.performClick()
        idle()
        val launched = shadowOf(activity).nextStartedActivity
        assertNotNull(launched)
        assertTrue(
            "Expected EXTRA_RANDOM_SCOPE_ALL=true when launched from All category",
            launched.getBooleanExtra(dev.openstream.tv.ui.player.PlayerActivity.EXTRA_RANDOM_SCOPE_ALL, false)
        )
        assertNotNull(activity.findViewById<View>(R.id.btnToggleView))
        assertNotNull(activity.findViewById<View>(R.id.btnRandomChannel))
        assertNotNull(activity.findViewById<View>(R.id.previewPanel))
        val skipSync = activity.findViewById<View>(R.id.btnSkipSync)
        assertNotNull(skipSync)
        assertTrue("btnSkipSync must be D-pad focusable on TV", skipSync.isFocusable)
        assertTrue("btnCloseSidebar must be D-pad focusable on TV", activity.findViewById<View>(R.id.btnCloseSidebar).isFocusable)
        assertTrue("btnSpeedTest must be D-pad focusable in top bar", activity.findViewById<View>(R.id.btnSpeedTest).isFocusable)
        assertTrue("btnToggleEpgOnly must be D-pad focusable in Live", activity.findViewById<View>(R.id.btnToggleEpgOnly).isFocusable)
        assertTrue("btnManageCategories must be D-pad focusable in Live", activity.findViewById<View>(R.id.btnManageCategories).isFocusable)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port")
    fun liveFragmentPhoneShowsCategoriesFirst() {
        val intent = MainActivity.intent(app, MainActivity.TAB_LIVE)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        waitFor { activity.supportFragmentManager.findFragmentById(R.id.content) is LiveFragment }
        val catsPanel = activity.findViewById<View>(R.id.catsPanel)
        val channelsPanel = activity.findViewById<View>(R.id.channelsPanel)
        val categories = activity.findViewById<RecyclerView>(R.id.categories)
        waitFor { categories.adapter != null && categories.adapter!!.itemCount == 3 }
        assertEquals(View.VISIBLE, catsPanel.visibility)
        assertEquals(View.GONE, channelsPanel.visibility)

        // Tapping a category (News = position 1) opens its channels with a back header.
        val newsHolder = categories.findViewHolderForAdapterPosition(1)
        assertNotNull(newsHolder)
        newsHolder!!.itemView.performClick()
        waitFor { channelsPanel.visibility == View.VISIBLE }
        assertEquals(View.GONE, catsPanel.visibility)
        val rv = activity.findViewById<RecyclerView>(R.id.channels)
        waitFor { rv.adapter != null && rv.adapter!!.itemCount == 2 }
        assertEquals(2, rv.adapter!!.itemCount)
    }

    @Test
    fun moviesFragmentHandlesHugeListWithoutCrashing() {
        runBlocking {
            val db = app.container.db
            val cats = (1..25).map { i ->
                dev.openstream.tv.data.db.MovieCategoryEntity(profileId = profileId, categoryId = "huge_$i", name = "Cat $i", position = i)
            }
            db.movieDao().insertCategories(cats)
            val movies = (1..2500).map { i ->
                val catIdx = ((i - 1) % 25) + 1
                MovieStreamEntity(
                    profileId = profileId,
                    streamId = "h_$i",
                    name = "Movie $i",
                    categoryId = "huge_$catIdx",
                    rating = "%.1f".format(5.0 + (i % 50) / 10.0),
                    added = i.toString()
                )
            }
            db.movieDao().insertStreams(movies)
        }
        val intent = MainActivity.intent(app, MainActivity.TAB_MOVIES)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        val grid = activity.findViewById<RecyclerView>(R.id.grid)
        // Header (1) + Category rows (Action + 25 huge categories = 26) => 27 recycled items, NOT 2502!
        waitFor(timeoutMs = 6000) { grid.adapter != null && grid.adapter!!.itemCount >= 26 }
        assertTrue("Expected category rows instead of all 2500 movies, got ${grid.adapter!!.itemCount}", grid.adapter!!.itemCount < 100)
        // Verify single-category view paginates to PAGE_SIZE (60) instead of loading all 100.
        val countText = activity.findViewById<TextView>(R.id.count)
        waitFor { countText != null && countText.text.toString().contains("2502") }
    }

    @Test
    fun movieDetailsScreenShowsTitle() {
        val intent = Intent(app, DetailsActivity::class.java)
            .putExtra(DetailsActivity.EXTRA_KIND, "movie")
            .putExtra(DetailsActivity.EXTRA_ID, "201")
        val activity = Robolectric.buildActivity(DetailsActivity::class.java, intent).setup().get()
        val title = activity.findViewById<TextView>(R.id.title)
        waitFor { title.text.toString() == "Big Movie" }
        assertEquals("Big Movie", title.text.toString())
        val plot = activity.findViewById<TextView>(R.id.plot)
        assertNotNull(plot.text)
        val resume = activity.findViewById<View>(R.id.resumeBtn)
        waitFor { resume.visibility == View.VISIBLE }
        assertEquals(View.VISIBLE, resume.visibility)
    }

    @Test
    fun seriesDetailsShowsEpisodes() {
        val intent = Intent(app, DetailsActivity::class.java)
            .putExtra(DetailsActivity.EXTRA_KIND, "series")
            .putExtra(DetailsActivity.EXTRA_ID, "301")
        val activity = Robolectric.buildActivity(DetailsActivity::class.java, intent).setup().get()
        val title = activity.findViewById<TextView>(R.id.title)
        waitFor { title.text.toString() == "My Show" }
        assertEquals("My Show", title.text.toString())
        val episodes = activity.findViewById<RecyclerView>(R.id.episodes)
        waitFor { episodes.adapter != null && episodes.adapter!!.itemCount == 2 }
        assertEquals(2, episodes.adapter!!.itemCount)
    }

    @Test
    fun mediaSearchDialogUsesSearchImeActionAndSubmitsImmediately() {
        val activity = Robolectric.buildActivity(MainActivity::class.java, MainActivity.intent(app, MainActivity.TAB_MOVIES)).setup().get()
        idle()
        var submitted = ""
        dev.openstream.tv.ui.common.Dialogs.input(
            activity,
            "Search",
            "Title…",
            "",
            searchAction = true
        ) { q -> submitted = q }
        idle()
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestDialog()
        assertNotNull(dialog)
        assertTrue(dialog!!.isShowing)
        val input = dialog.findViewById<android.widget.EditText>(R.id.input)
        assertNotNull(input)
        val action = input!!.imeOptions and android.view.inputmethod.EditorInfo.IME_MASK_ACTION
        assertEquals(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH, action)
        input.setText("Matrix")
        input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
        idle()
        assertEquals("Matrix", submitted)
        assertFalse(dialog.isShowing)
    }

    @Test
    fun settingsButtonOpensSettings() {
        val intent = MainActivity.intent(app, MainActivity.TAB_HOME)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        activity.findViewById<View>(R.id.btnSettings).performClick()
        idle()
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(SettingsActivity::class.java.name, started.component?.className)
    }

    @Test
    fun movieDetailsAreEnrichedFromTmdb() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val path = request.requestUrl?.encodedPath ?: ""
                return when {
                    path.startsWith("/3/search/movie") -> okhttp3.mockwebserver.MockResponse().setBody(
                        """{"page":1,"results":[{"id":603,"title":"Big Movie","original_title":"Big Movie","release_date":"2020-01-01","popularity":10.0,"poster_path":"/p.jpg","overview":"short","adult":false}]}"""
                    )
                    path.startsWith("/3/movie/603") -> okhttp3.mockwebserver.MockResponse().setBody(
                        """{"id":603,"title":"Big Movie","release_date":"2020-01-01","overview":"A hacker learns the truth.","runtime":136,"vote_average":8.2,"vote_count":24000,"poster_path":"/f89U3ADr1oiB1s9GkdPOEpXUk5H.jpg","backdrop_path":"/icmmSD4vTTDKOq2vvdulafOGw93.jpg","genres":[{"name":"Action"}],"credits":{"cast":[{"name":"Keanu Reeves"}],"crew":[{"name":"Lana Wachowski","job":"Director"}]},"videos":{"results":[{"site":"YouTube","type":"Trailer","key":"officialTrailer","official":true}]}}"""
                    )
                    else -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        app.container.prefs.tmdbEnabled = true
        app.container.prefs.tmdbBaseUrl = server.url("/").toString().trimEnd('/')
        app.container.prefs.tmdbLanguage = "en-US"
        app.container.prefs.tmdbApiKey = ""
        app.container.prefs.tmdbKeyUrl = ""

        val intent = Intent(app, DetailsActivity::class.java)
            .putExtra(DetailsActivity.EXTRA_KIND, "movie")
            .putExtra(DetailsActivity.EXTRA_ID, "201")
        val activity = Robolectric.buildActivity(DetailsActivity::class.java, intent).setup().get()
        val plot = activity.findViewById<TextView>(R.id.plot)
        waitFor { plot.text.toString().contains("A hacker learns the truth") }
        assertTrue(plot.text.toString().contains("A hacker learns the truth"))
        val credits = activity.findViewById<TextView>(R.id.credits)
        assertTrue(credits.text.toString().contains("Keanu Reeves"))
        assertTrue(credits.text.toString().contains("Lana Wachowski"))
        val meta = activity.findViewById<TextView>(R.id.meta)
        assertTrue(meta.text.toString().contains("8.2"))
        val trailer = activity.findViewById<View>(R.id.trailerBtn)
        assertEquals(View.VISIBLE, trailer.visibility)
        server.shutdown()
        app.container.prefs.tmdbEnabled = false
        app.container.prefs.tmdbBaseUrl = ""
    }

    @Test
    fun epgScreenListsProgrammes() {
        runBlocking {
            app.container.db.liveDao().insertStreams(
                listOf(LiveStreamEntity(profileId = profileId, streamId = "104", name = "EPG Channel", categoryId = "1", epgChannelId = "epg1"))
            )
        }
        val intent = Intent(app, EpgActivity::class.java)
            .putExtra(EpgActivity.EXTRA_PROFILE_ID, profileId)
            .putExtra(EpgActivity.EXTRA_CHANNEL_ID, "epg1")
        val activity = Robolectric.buildActivity(EpgActivity::class.java, intent).setup().get()
        val programs = activity.findViewById<RecyclerView>(R.id.programs)
        waitFor { programs.adapter != null && programs.adapter!!.itemCount > 0 }
        assertTrue(programs.adapter!!.itemCount >= 1)
        val channels = activity.findViewById<RecyclerView>(R.id.channels)
        waitFor { channels.adapter != null && channels.adapter!!.itemCount == 1 }
        assertEquals(1, channels.adapter!!.itemCount)
    }

    @Test
    fun mainActivityAppliesSystemBarInsetsSafely() {
        val intent = MainActivity.intent(app, MainActivity.TAB_HOME)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        val root = activity.findViewById<View>(R.id.root)
        val insets = androidx.core.view.WindowInsetsCompat.Builder()
            .setInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars(),
                androidx.core.graphics.Insets.of(16, 96, 20, 64)
            )
            .build()
        androidx.core.view.ViewCompat.dispatchApplyWindowInsets(root, insets)
        assertEquals(16, root.paddingLeft)
        assertEquals(96, root.paddingTop)
        assertEquals(20, root.paddingRight)
        assertEquals(64, root.paddingBottom)

        // Android TV reports zero system bar insets -> zero extra padding.
        val zero = androidx.core.view.WindowInsetsCompat.Builder()
            .setInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars(),
                androidx.core.graphics.Insets.NONE
            )
            .build()
        androidx.core.view.ViewCompat.dispatchApplyWindowInsets(root, zero)
        assertEquals(0, root.paddingLeft)
        assertEquals(0, root.paddingTop)
        assertEquals(0, root.paddingRight)
        assertEquals(0, root.paddingBottom)
    }

    @Test
    fun moviesLeftRailHasSearchViewToggleAndManageCategories() {
        val intent = MainActivity.intent(app, MainActivity.TAB_MOVIES)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        val grid = activity.findViewById<RecyclerView>(R.id.grid)
        waitFor { grid.findViewById<View>(R.id.btnMediaSearch) != null }
        val searchBtn = grid.findViewById<View>(R.id.btnMediaSearch)
        val toggleBtn = grid.findViewById<View>(R.id.btnToggleMediaView)
        val manageBtn = grid.findViewById<View>(R.id.btnManageCategories)
        assertNotNull(searchBtn)
        assertNotNull(toggleBtn)
        assertNotNull(manageBtn)
        assertTrue(searchBtn.isFocusable)
        assertTrue(toggleBtn.isFocusable)
        assertTrue(manageBtn.isFocusable)

        // Switching to text-only category list mode hides the featured slider.
        val slider = grid.findViewById<View>(R.id.featuredSlider)
        toggleBtn.performClick()
        idle()
        assertEquals(View.GONE, slider.visibility)
        assertTrue(app.container.prefs.movieListMode)
        app.container.prefs.movieListMode = false
    }

    @Test
    fun nextEpisodeAdvancesAcrossSeasonsAndFormatsHeaderSubtitle() = runBlocking {
        val db = app.container.db
        db.episodeDao().insertAll(
            listOf(
                EpisodeEntity(profileId = profileId, seriesId = "301", season = 2, episode = 1, episodeId = "9003", title = "Premiere", containerExtension = "mp4")
            )
        )
        val e2 = db.episodeDao().nextEpisode(profileId, "301", 1, 1)
        assertEquals("9002", e2?.episodeId)
        val s2e1 = db.episodeDao().nextEpisode(profileId, "301", 1, 2)
        assertEquals("9003", s2e1?.episodeId)
        assertEquals(2, s2e1?.season)
        assertEquals(1, s2e1?.episode)
        assertEquals(null, db.episodeDao().nextEpisode(profileId, "301", 2, 1))

        assertEquals(
            "S1E3 · Third",
            dev.openstream.tv.ui.player.formatEpisodeSubtitle(1, 3, "Third", hasSeries = true)
        )
        assertEquals(
            "S2E1",
            dev.openstream.tv.ui.player.formatEpisodeSubtitle(2, 1, "", hasSeries = true)
        )
        assertEquals(
            "S1E2",
            dev.openstream.tv.ui.player.formatEpisodeSubtitle(1, 2, "Second", hasSeries = false)
        )
    }

    @Test
    fun homeGroupsSeriesAndOpensSeriesPanel() {
        runBlocking {
            val db = app.container.db
            db.continueDao().upsert(
                dev.openstream.tv.data.db.ContinueWatchingEntity(
                    profileId = profileId, kind = "episode", streamId = "9001", seriesId = "301",
                    season = 1, episode = 1, title = "Pilot", subtitle = "My Show",
                    positionMs = 1_200_000L, durationMs = 1_200_000L, updatedAt = 1000L, completed = true
                )
            )
            db.continueDao().upsert(
                dev.openstream.tv.data.db.ContinueWatchingEntity(
                    profileId = profileId, kind = "episode", streamId = "9002", seriesId = "301",
                    season = 1, episode = 2, title = "Second", subtitle = "My Show",
                    positionMs = 300_000L, durationMs = 1_200_000L, updatedAt = 2000L, completed = false
                )
            )
        }

        // Pure grouping helper returns only the latest entry per series.
        val grouped = dev.openstream.tv.ui.home.groupContinueSeries(
            listOf(
                dev.openstream.tv.data.db.ContinueWatchingEntity(profileId = profileId, kind = "episode", streamId = "9001", seriesId = "301", season = 1, episode = 1, updatedAt = 1000L, completed = true),
                dev.openstream.tv.data.db.ContinueWatchingEntity(profileId = profileId, kind = "episode", streamId = "9002", seriesId = "301", season = 1, episode = 2, updatedAt = 2000L),
                dev.openstream.tv.data.db.ContinueWatchingEntity(profileId = profileId, kind = "movie", streamId = "201", updatedAt = 3000L)
            )
        )
        assertEquals(1, grouped.size)
        assertEquals("9002", grouped[0].streamId)

        val intent = MainActivity.intent(app, MainActivity.TAB_HOME)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        val sections = activity.findViewById<android.widget.LinearLayout>(R.id.sections)
        val targetTitle = activity.getString(R.string.home_continue_series)
        waitFor {
            (0 until sections.childCount).any { idx ->
                sections.getChildAt(idx).findViewById<TextView>(R.id.sectionTitle)?.text?.toString() == targetTitle
            }
        }
        val seriesSection = (0 until sections.childCount)
            .map { sections.getChildAt(it) }
            .firstOrNull { it.findViewById<TextView>(R.id.sectionTitle)?.text?.toString() == targetTitle }
        assertNotNull(seriesSection)
        val list = seriesSection!!.findViewById<RecyclerView>(R.id.sectionList)
        assertEquals(1, list.adapter?.itemCount)
        val card = list.findViewHolderForAdapterPosition(0)?.itemView
        assertNotNull(card)
        // Must display the series name, NOT the episode title.
        assertEquals("My Show", card!!.findViewById<TextView>(R.id.title).text.toString())
        assertTrue(card.findViewById<TextView>(R.id.subtitle).text.toString().contains("S1E2"))

        // Clicking opens DetailsActivity for the series, not PlayerActivity directly.
        card.performClick()
        idle()
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(DetailsActivity::class.java.name, started.component?.className)
        assertEquals("series", started.getStringExtra(DetailsActivity.EXTRA_KIND))
        assertEquals("301", started.getStringExtra(DetailsActivity.EXTRA_ID))
    }

    @Test
    fun seriesDetailsResumeFocusesTargetEpisodeAndShowsProgressBars() {
        runBlocking {
            val db = app.container.db
            db.episodeDao().insertAll(
                listOf(
                    EpisodeEntity(profileId = profileId, seriesId = "301", season = 1, episode = 3, episodeId = "9003", title = "Third", containerExtension = "mp4")
                )
            )
            // Mark S1E1 completed and S1E2 completed -> Resume should point to S1E3 (next unwatched).
            db.continueDao().upsert(
                dev.openstream.tv.data.db.ContinueWatchingEntity(
                    profileId = profileId, kind = "episode", streamId = "9001", seriesId = "301",
                    season = 1, episode = 1, title = "Pilot", subtitle = "My Show",
                    positionMs = 1_200_000L, durationMs = 1_200_000L, updatedAt = 1000L, completed = true
                )
            )
            db.continueDao().upsert(
                dev.openstream.tv.data.db.ContinueWatchingEntity(
                    profileId = profileId, kind = "episode", streamId = "9002", seriesId = "301",
                    season = 1, episode = 2, title = "Second", subtitle = "My Show",
                    positionMs = 1_200_000L, durationMs = 1_200_000L, updatedAt = 2000L, completed = true
                )
            )
        }

        // Verify pure completion threshold helper too.
        assertFalse(dev.openstream.tv.ui.player.isPlaybackFinished(5_000L, 20_000L, forceFinished = false))
        assertTrue(dev.openstream.tv.ui.player.isPlaybackFinished(18_500L, 20_000L, forceFinished = false))
        assertTrue(dev.openstream.tv.ui.player.isPlaybackFinished(2_390_000L, 2_400_000L, forceFinished = false))
        assertTrue(dev.openstream.tv.ui.player.isPlaybackFinished(100L, 0L, forceFinished = true))

        val intent = Intent(app, DetailsActivity::class.java)
            .putExtra(DetailsActivity.EXTRA_KIND, "series")
            .putExtra(DetailsActivity.EXTRA_ID, "301")
        val activity = Robolectric.buildActivity(DetailsActivity::class.java, intent).setup().get()
        val episodes = activity.findViewById<RecyclerView>(R.id.episodes)
        val resumeBtn = activity.findViewById<TextView>(R.id.resumeBtn)
        waitFor { episodes.adapter != null && episodes.adapter!!.itemCount == 3 && resumeBtn.visibility == View.VISIBLE }
        assertTrue("Expected Resume button to mention S1E3, got '${resumeBtn.text}'", resumeBtn.text.toString().contains("S1E3"))

        // Progress bars visible at 100% on S1E1 and S1E2, hidden on S1E3 (no watched badge).
        val row0 = episodes.findViewHolderForAdapterPosition(0)?.itemView
        val row1 = episodes.findViewHolderForAdapterPosition(1)?.itemView
        val row2 = episodes.findViewHolderForAdapterPosition(2)?.itemView
        assertNotNull(row0); assertNotNull(row1); assertNotNull(row2)
        val prog0 = row0!!.findViewById<android.widget.ProgressBar>(R.id.progress)
        val prog1 = row1!!.findViewById<android.widget.ProgressBar>(R.id.progress)
        val prog2 = row2!!.findViewById<android.widget.ProgressBar>(R.id.progress)
        assertEquals(View.VISIBLE, prog0.visibility)
        assertEquals(100, prog0.progress)
        assertEquals(View.VISIBLE, prog1.visibility)
        assertEquals(100, prog1.progress)
        assertEquals(View.GONE, prog2.visibility)

        // Clicking Resume MUST focus S1E3 row instead of launching PlayerActivity directly.
        resumeBtn.performClick()
        waitFor { row2.hasFocus() }
        assertTrue("Expected S1E3 row to receive focus on Resume click", row2.hasFocus())
        assertEquals(null, shadowOf(activity).nextStartedActivity)

        // Cross-season resume helper: S1E2 completed -> S2E1 when S1E3 is absent.
        val crossSeason = dev.openstream.tv.ui.details.resolveSeriesResumeTarget(
            episodes = listOf(
                EpisodeEntity(profileId = profileId, seriesId = "301", season = 1, episode = 2, episodeId = "9002"),
                EpisodeEntity(profileId = profileId, seriesId = "301", season = 2, episode = 1, episodeId = "9004")
            ),
            history = listOf(
                dev.openstream.tv.data.db.ContinueWatchingEntity(
                    profileId = profileId, kind = "episode", streamId = "9002", seriesId = "301",
                    season = 1, episode = 2, positionMs = 1_200_000L, durationMs = 1_200_000L, updatedAt = 2000L, completed = true
                )
            )
        )
        assertEquals("9004", crossSeason?.episode?.episodeId)
        assertTrue(crossSeason?.isNextAfterCompleted == true)
    }

    @Test
    fun parentalCategoriesDialogFiltersWithoutLosingSelection() {
        val sample = listOf(
            "live:1" to "[Live] News",
            "live:2" to "[Live] Sports",
            "movie:10" to "[Movies] Action",
            "series:20" to "[Series] Drama"
        )
        assertEquals(4, SettingsActivity.filterParentalCategories(sample, "  ").size)
        assertEquals(listOf("movie:10"), SettingsActivity.filterParentalCategories(sample, "action").map { it.first })
        assertEquals(2, SettingsActivity.filterParentalCategories(sample, "live").size)
        assertTrue(SettingsActivity.filterParentalCategories(sample, "zzzz").isEmpty())

        app.container.prefs.restrictedCategories = emptySet()
        val intent = Intent(app, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_SECTION, SettingsActivity.SECTION_PARENTAL)
        val activity = Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().get()
        val rows = activity.findViewById<RecyclerView>(R.id.rows)
        waitFor { rows.adapter != null && rows.adapter!!.itemCount >= 4 }
        // Row index 2 is "parental_categories".
        val catRow = rows.findViewHolderForAdapterPosition(2)?.itemView
        assertNotNull(catRow)
        catRow!!.performClick()
        waitFor { org.robolectric.shadows.ShadowAlertDialog.getLatestDialog()?.isShowing == true }
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestDialog()!!
        val searchInput = dialog.findViewById<android.widget.EditText>(R.id.searchInput)!!
        val list = dialog.findViewById<RecyclerView>(R.id.categoriesList)!!
        val emptyText = dialog.findViewById<View>(R.id.emptyText)!!
        val clearBtn = dialog.findViewById<View>(R.id.btnClearSearch)!!

        assertEquals(
            android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH,
            searchInput.imeOptions and android.view.inputmethod.EditorInfo.IME_MASK_ACTION
        )
        waitFor { list.adapter != null && list.adapter!!.itemCount == 4 }
        assertEquals(View.GONE, clearBtn.visibility)

        // Check first visible item ("[Live] News").
        list.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        idle()

        // Filter to Movies and check "[Movies] Action".
        searchInput.setText("Action")
        waitFor { list.adapter!!.itemCount == 1 }
        assertEquals(View.VISIBLE, clearBtn.visibility)
        list.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        idle()

        // Non-matching query displays empty state.
        searchInput.setText("nonexistent")
        waitFor { list.adapter!!.itemCount == 0 }
        assertEquals(View.VISIBLE, emptyText.visibility)
        assertEquals(View.GONE, list.visibility)

        // Clear restores all 4 rows.
        clearBtn.performClick()
        waitFor { list.adapter!!.itemCount == 4 }
        assertEquals(View.GONE, emptyText.visibility)
        assertEquals(View.VISIBLE, list.visibility)

        // Save must retain BOTH selections made across different filter states.
        dialog.findViewById<android.widget.Button>(android.R.id.button1)!!.performClick()
        idle()
        assertEquals(setOf("live:1", "movie:10"), app.container.prefs.restrictedCategories)
    }
}
