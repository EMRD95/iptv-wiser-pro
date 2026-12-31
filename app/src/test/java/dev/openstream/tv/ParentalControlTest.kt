package dev.openstream.tv

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.db.ContinueWatchingEntity
import dev.openstream.tv.data.db.EpisodeEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.LiveCategoryEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.MovieCategoryEntity
import dev.openstream.tv.data.db.MovieStreamEntity
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.data.db.RecentLiveEntity
import dev.openstream.tv.data.db.ReminderEntity
import dev.openstream.tv.data.db.SeriesCategoryEntity
import dev.openstream.tv.data.db.SeriesStreamEntity
import dev.openstream.tv.ui.MainActivity
import dev.openstream.tv.ui.details.DetailsActivity
import dev.openstream.tv.ui.epg.EpgActivity
import dev.openstream.tv.ui.live.LiveEpgFilter
import dev.openstream.tv.ui.settings.SettingsActivity
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w1280dp-h720dp-land")
class ParentalControlTest {

    private lateinit var app: OpenStreamApp
    private var profileId: Long = 0

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val db = app.container.db
        runBlocking {
            profileId = db.profileDao().insert(
                ProfileEntity(name = "Parental", type = "m3u", m3uUrl = "file:p.m3u", epgUrl = "")
            )
            db.liveDao().insertCategories(
                listOf(
                    LiveCategoryEntity(profileId = profileId, categoryId = "l_ok", name = "News"),
                    LiveCategoryEntity(profileId = profileId, categoryId = "l_blk", name = "Blocked Live")
                )
            )
            db.liveDao().insertStreams(
                listOf(
                    LiveStreamEntity(profileId = profileId, streamId = "1", name = "News TV", categoryId = "l_ok", epgChannelId = "epg_ok"),
                    LiveStreamEntity(profileId = profileId, streamId = "2", name = "Secret TV", categoryId = "l_blk", epgChannelId = "epg_blk")
                )
            )
            db.movieDao().insertCategories(
                listOf(
                    MovieCategoryEntity(profileId = profileId, categoryId = "m_ok", name = "Family"),
                    MovieCategoryEntity(profileId = profileId, categoryId = "m_blk", name = "Blocked Movies")
                )
            )
            db.movieDao().insertStreams(
                listOf(
                    MovieStreamEntity(profileId = profileId, streamId = "10", name = "Safe Film", categoryId = "m_ok", rating = "6.0", added = "100"),
                    MovieStreamEntity(profileId = profileId, streamId = "11", name = "Secret Film", categoryId = "m_blk", rating = "9.9", added = "200")
                )
            )
            db.seriesDao().insertCategories(
                listOf(
                    SeriesCategoryEntity(profileId = profileId, categoryId = "s_ok", name = "Kids"),
                    SeriesCategoryEntity(profileId = profileId, categoryId = "s_blk", name = "Blocked Series")
                )
            )
            db.seriesDao().insertStreams(
                listOf(
                    SeriesStreamEntity(profileId = profileId, seriesId = "20", name = "Safe Show", categoryId = "s_ok", rating = "7.0", lastModified = "100"),
                    SeriesStreamEntity(profileId = profileId, seriesId = "21", name = "Secret Show", categoryId = "s_blk", rating = "9.8", lastModified = "200")
                )
            )
            db.episodeDao().insertAll(
                listOf(
                    EpisodeEntity(profileId = profileId, seriesId = "21", season = 1, episode = 1, episodeId = "2101", title = "Secret Ep")
                )
            )
            db.continueDao().upsert(
                ContinueWatchingEntity(profileId = profileId, kind = "movie", streamId = "10", title = "Safe Film", positionMs = 120_000L, durationMs = 600_000L, updatedAt = 10L)
            )
            db.continueDao().upsert(
                ContinueWatchingEntity(profileId = profileId, kind = "movie", streamId = "11", title = "Secret Film", positionMs = 120_000L, durationMs = 600_000L, updatedAt = 20L)
            )
            // Intentionally leave categoryId empty on episode continue row to verify DB series lookup!
            db.continueDao().upsert(
                ContinueWatchingEntity(profileId = profileId, kind = "episode", streamId = "2101", seriesId = "21", season = 1, episode = 1, title = "Secret Ep", subtitle = "Secret Show", categoryId = "", positionMs = 120_000L, durationMs = 600_000L, updatedAt = 30L)
            )
            db.favoriteDao().insert(FavoriteEntity(profileId = profileId, kind = "live", streamId = "2", name = "Secret TV", categoryId = "l_blk"))
            db.favoriteDao().insert(FavoriteEntity(profileId = profileId, kind = "movie", streamId = "11", name = "Secret Film", categoryId = "m_blk"))
            db.recentLiveDao().upsert(RecentLiveEntity(profileId = profileId, streamId = "1", name = "News TV", categoryId = "l_ok", watchedAt = 10L))
            db.recentLiveDao().upsert(RecentLiveEntity(profileId = profileId, streamId = "2", name = "Secret TV", categoryId = "l_blk", watchedAt = 20L))
            db.reminderDao().insert(ReminderEntity(profileId = profileId, channelId = "epg_blk", streamId = "2", channelName = "Secret TV", programTitle = "Late Show", startUtc = System.currentTimeMillis() + 60_000L))
            db.reminderDao().insert(ReminderEntity(profileId = profileId, channelId = "epg_ok", streamId = "1", channelName = "News TV", programTitle = "Morning News", startUtc = System.currentTimeMillis() + 60_000L))
        }
        val prefs = app.container.prefs
        prefs.activeProfileId = profileId
        prefs.hideLiveWithoutEpg = false
        prefs.pin = "1234"
        prefs.parentalEnabled = true
        prefs.showRestrictedCategories = false
        prefs.restrictedCategories = setOf("live:l_blk", "movie:m_blk", "series:s_blk")
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun waitFor(timeoutMs: Long = 4000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            idle()
            if (cond()) return
            Thread.sleep(30)
        }
        idle()
    }

    @Test
    fun parentalFilterHidesBlockedItemsEverywhereInDatabaseAndHelpers() = runBlocking {
        val db = app.container.db
        val prefs = app.container.prefs

        val blockedLive = ParentalFilter.sqlBlockedArg(prefs, "live")
        val blockedMovies = ParentalFilter.sqlBlockedArg(prefs, "movie")
        val blockedSeries = ParentalFilter.sqlBlockedArg(prefs, "series")

        assertEquals(1, LiveEpgFilter.count(db, profileId, epgOnly = false, blockedCats = blockedLive))
        assertEquals(listOf("1"), LiveEpgFilter.streams(db, profileId, "", false, blockedLive).map { it.streamId })
        assertTrue(LiveEpgFilter.search(db, profileId, "Secret", false, blockedLive).isEmpty())
        assertEquals("1", LiveEpgFilter.randomStream(db, profileId, false, blockedLive)?.streamId)

        assertEquals(listOf("10"), db.movieDao().recentAllFiltered(profileId, 20, blockedMovies).map { it.streamId })
        assertTrue(db.movieDao().searchFiltered(profileId, "Secret", blockedMovies).isEmpty())
        assertEquals(listOf("20"), db.seriesDao().recentAllFiltered(profileId, 20, blockedSeries).map { it.seriesId })
        assertTrue(db.seriesDao().searchFiltered(profileId, "Secret", blockedSeries).isEmpty())

        val filteredCont = ParentalFilter.filterContinue(db, profileId, prefs, db.continueDao().list(profileId, 50))
        assertEquals(listOf("10"), filteredCont.map { it.streamId })

        val filteredFavs = ParentalFilter.filterFavorites(db, profileId, prefs, db.favoriteDao().all(profileId))
        assertTrue(filteredFavs.isEmpty())

        val filteredRecents = ParentalFilter.filterRecentLive(db, profileId, prefs, db.recentLiveDao().list(profileId, 20))
        assertEquals(listOf("1"), filteredRecents.map { it.streamId })

        val filteredReminders = ParentalFilter.filterReminders(db, profileId, prefs, db.reminderDao().list(profileId))
        assertEquals(listOf("1"), filteredReminders.map { it.streamId })

        assertTrue(ParentalFilter.isStreamIdBlocked(db, profileId, prefs, "live", "2"))
        assertFalse(ParentalFilter.isStreamIdBlocked(db, profileId, prefs, "live", "1"))
        assertTrue(ParentalFilter.isStreamIdBlocked(db, profileId, prefs, "movie", "11"))
        assertTrue(ParentalFilter.isStreamIdBlocked(db, profileId, prefs, "episode", "2101", seriesId = "21"))
    }

    @Test
    fun settingsDisablingParentalAndEditingCategoriesRequirePin() {
        val intent = Intent(app, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_SECTION, SettingsActivity.SECTION_PARENTAL)
        val activity = Robolectric.buildActivity(SettingsActivity::class.java, intent).setup().get()
        val rows = activity.findViewById<RecyclerView>(R.id.rows)
        waitFor { rows.adapter != null && rows.adapter!!.itemCount == 4 }
        // parental_show toggle must be gone so locked content can never be exposed while enabled.
        assertEquals(4, rows.adapter!!.itemCount)

        // 1. Toggling parental_enabled OFF with wrong PIN keeps it enabled.
        val toggleRow = rows.findViewHolderForAdapterPosition(0)!!.itemView
        val sw = toggleRow.findViewById<android.widget.CompoundButton>(R.id.settingSwitch)
        sw.performClick()
        idle()
        val d1 = ShadowAlertDialog.getLatestDialog()!!
        assertTrue(d1.isShowing)
        d1.findViewById<EditText>(R.id.input)!!.setText("0000")
        d1.findViewById<View>(android.R.id.button1)!!.performClick()
        idle()
        assertTrue("Wrong PIN must NOT disable parental control", app.container.prefs.parentalEnabled)

        // 2. Opening restricted categories picker while enabled requires PIN.
        rows.findViewHolderForAdapterPosition(2)!!.itemView.performClick()
        idle()
        val d2 = ShadowAlertDialog.getLatestDialog()!!
        assertTrue(d2.isShowing)
        d2.findViewById<View>(android.R.id.button2)!!.performClick()
        idle()
        assertTrue(app.container.prefs.parentalEnabled)

        // 3. Toggling parental_enabled OFF with RIGHT PIN disables it cleanly.
        rows.findViewHolderForAdapterPosition(0)!!.itemView.findViewById<View>(R.id.settingSwitch).performClick()
        idle()
        val d3 = ShadowAlertDialog.getLatestDialog()!!
        d3.findViewById<EditText>(R.id.input)!!.setText("1234")
        d3.findViewById<View>(android.R.id.button1)!!.performClick()
        idle()
        assertFalse(app.container.prefs.parentalEnabled)
    }

    @Test
    fun homeLiveSearchAndDetailsHideOrGateBlockedContent() {
        // Home must NOT contain "Secret Film", "Secret Show", or "Secret TV".
        val homeAct = Robolectric.buildActivity(MainActivity::class.java, MainActivity.intent(app, MainActivity.TAB_HOME)).setup().get()
        waitFor { homeAct.findViewById<LinearLayout>(R.id.sections).childCount > 0 }
        val heroTitle = homeAct.findViewById<TextView>(R.id.hello).text.toString()
        assertFalse("Hero leaked blocked media: $heroTitle", heroTitle.contains("Secret"))
        val allHomeTexts = collectTexts(homeAct.findViewById(R.id.sections))
        assertTrue("Home leaked blocked item: $allHomeTexts", allHomeTexts.none { it.contains("Secret") })

        // Live All must show only News TV (count 1).
        val liveAct = Robolectric.buildActivity(MainActivity::class.java, MainActivity.intent(app, MainActivity.TAB_LIVE)).setup().get()
        val cats = liveAct.findViewById<RecyclerView>(R.id.categories)
        waitFor { cats.adapter != null && cats.adapter!!.itemCount >= 2 }
        val catTexts = collectTexts(cats)
        assertTrue("Live leaked blocked category: $catTexts", catTexts.none { it.contains("Blocked Live") })

        // EPG must not list blocked channel.
        val epgAct = Robolectric.buildActivity(
            EpgActivity::class.java,
            Intent(app, EpgActivity::class.java).putExtra(EpgActivity.EXTRA_PROFILE_ID, profileId)
        ).setup().get()
        waitFor { epgAct.findViewById<RecyclerView>(R.id.channels).adapter != null }
        val epgTexts = collectTexts(epgAct.findViewById(R.id.channels))
        assertTrue("EPG leaked blocked channel: $epgTexts", epgTexts.none { it.contains("Secret TV") })

        // DetailsActivity for a blocked movie must prompt PIN and finish when cancelled.
        val detAct = Robolectric.buildActivity(
            DetailsActivity::class.java,
            Intent(app, DetailsActivity::class.java).putExtra(DetailsActivity.EXTRA_KIND, "movie").putExtra(DetailsActivity.EXTRA_ID, "11")
        ).setup().get()
        waitFor { ShadowAlertDialog.getLatestDialog()?.isShowing == true }
        val pinDlg = ShadowAlertDialog.getLatestDialog()!!
        pinDlg.findViewById<View>(android.R.id.button2)!!.performClick()
        idle()
        assertTrue("Cancelling PIN in DetailsActivity must finish()", detAct.isFinishing)
    }

    @Test
    fun largeCatalogBatchedParentalMatchesLegacyAndHandlesOver900Blocked() = runBlocking {
        val db = app.container.db
        val prefs = app.container.prefs

        val movies = (1..4000).map { i ->
            val cat = if (i % 10 == 0) "m_blk" else "m_ok"
            MovieStreamEntity(profileId = profileId, streamId = "bm_$i", name = "Movie $i", categoryId = cat, added = (10000 + i).toString())
        }
        val series = (1..1500).map { i ->
            val cat = if (i % 10 == 0) "s_blk" else "s_ok"
            SeriesStreamEntity(profileId = profileId, seriesId = "bs_$i", name = "Series $i", categoryId = cat, lastModified = (10000 + i).toString())
        }
        db.movieDao().insertStreams(movies)
        db.seriesDao().insertStreams(series)
        val contItems = (1..100).map { i ->
            ContinueWatchingEntity(profileId = profileId, kind = "movie", streamId = "bm_$i", title = "Movie $i", positionMs = 5000L, durationMs = 10000L, updatedAt = 100L + i)
        } + (1..100).map { i ->
            ContinueWatchingEntity(profileId = profileId, kind = "episode", streamId = "bep_$i", seriesId = "bs_$i", season = 1, episode = 1, title = "Ep $i", subtitle = "Series $i", categoryId = "", positionMs = 5000L, durationMs = 10000L, updatedAt = 200L + i)
        }
        contItems.forEach { db.continueDao().upsert(it) }
        val favItems = (1..60).map { i ->
            FavoriteEntity(profileId = profileId, kind = "movie", streamId = "bm_$i", name = "Movie $i", categoryId = "")
        }
        favItems.forEach { db.favoriteDao().insert(it) }

        val rawCont = db.continueDao().list(profileId, 200)
        val rawFav = db.favoriteDao().all(profileId)
        val rawLive = db.recentLiveDao().list(profileId, 14)

        // Warm SQLite page cache once.
        db.movieDao().recentAll(profileId, 18)

        // Baseline: parental OFF
        val offStart = System.nanoTime()
        val offMovies = db.movieDao().recentAll(profileId, 18)
        val offSeries = db.seriesDao().recentAll(profileId, 18)
        val offEnd = System.nanoTime()

        // Legacy v1.0.13 pattern: correlated NOT EXISTS + N+1 sequential lookups (exact v1.0.13 behavior)
        val oldBlockedMovies = ParentalFilter.sqlBlockedArg(prefs, "movie")
        val oldBlockedSeries = ParentalFilter.sqlBlockedArg(prefs, "series")
        val legacyStart = System.nanoTime()
        val legacyMovies = db.movieDao().recentAllFiltered(profileId, 18, oldBlockedMovies)
        val legacySeries = db.seriesDao().recentAllFiltered(profileId, 18, oldBlockedSeries)
        val legacyBlkLive = ParentalFilter.blockedCategoryIds(db, profileId, prefs, "live")
        val legacyLive = rawLive.filter { r ->
            val s = db.liveDao().byStreamId(profileId, r.streamId)
            (s?.isAdult != true) && !legacyBlkLive.contains(s?.categoryId ?: r.categoryId)
        }
        val legacyBlkMovies = ParentalFilter.blockedCategoryIds(db, profileId, prefs, "movie")
        val legacyBlkSeries = ParentalFilter.blockedCategoryIds(db, profileId, prefs, "series")
        val legacyCont = rawCont.filter { item ->
            if (item.kind == "movie") {
                val m = db.movieDao().byStreamId(profileId, item.streamId)
                (m?.isAdult != true) && !legacyBlkMovies.contains(m?.categoryId ?: item.categoryId)
            } else {
                val s = db.seriesDao().bySeriesId(profileId, item.seriesId.ifBlank { item.streamId })
                (s?.isAdult != true) && !legacyBlkSeries.contains(s?.categoryId ?: item.categoryId)
            }
        }
        val legacySids = legacyCont.asSequence().filter { it.kind == "episode" && it.seriesId.isNotBlank() }.map { it.seriesId }.distinct().toList()
        val legacyMeta = legacySids.mapNotNull { sid -> db.seriesDao().bySeriesId(profileId, sid)?.let { sid to it } }.toMap()
        val legacyFav = rawFav.filter { fav ->
            when (fav.kind) {
                "live" -> {
                    val s = db.liveDao().byStreamId(profileId, fav.streamId)
                    (s?.isAdult != true) && !legacyBlkLive.contains(s?.categoryId ?: fav.categoryId)
                }
                "movie" -> {
                    val m = db.movieDao().byStreamId(profileId, fav.streamId)
                    (m?.isAdult != true) && !legacyBlkMovies.contains(m?.categoryId ?: fav.categoryId)
                }
                else -> {
                    val s = db.seriesDao().bySeriesId(profileId, fav.streamId)
                    (s?.isAdult != true) && !legacyBlkSeries.contains(s?.categoryId ?: fav.categoryId)
                }
            }
        }
        val legacyEnd = System.nanoTime()

        // Optimized snapshot + batched queries (zero N+1, zero correlated NOT EXISTS)
        val fastStart = System.nanoTime()
        val snap = ParentalFilter.loadSnapshot(db, profileId, prefs)
        val fastMovies = ParentalFilter.recentMovies(db, profileId, 18, snap)
        val fastSeries = ParentalFilter.recentSeries(db, profileId, 18, snap)
        val fastLive = ParentalFilter.filterRecentLive(db, profileId, prefs, rawLive, snap)
        val (fastCont, fastMeta) = ParentalFilter.filterContinueWithSeriesMeta(db, profileId, prefs, rawCont, snap)
        val fastFav = ParentalFilter.filterFavorites(db, profileId, prefs, rawFav, snap)
        val fastEnd = System.nanoTime()

        val offMs = (offEnd - offStart) / 1_000_000.0
        val legacyMs = (legacyEnd - legacyStart) / 1_000_000.0
        val fastMs = (fastEnd - fastStart) / 1_000_000.0
        println("BENCHMARK_PARENTAL off=${"%.1f".format(offMs)}ms legacy=${"%.1f".format(legacyMs)}ms fast=${"%.1f".format(fastMs)}ms (offMovies=${offMovies.size}, offSeries=${offSeries.size})")

        // Exact parity with legacy filtering & zero leaked blocked items
        assertEquals(legacyMovies.map { it.streamId }, fastMovies.map { it.streamId })
        assertEquals(legacySeries.map { it.seriesId }, fastSeries.map { it.seriesId })
        assertEquals(legacyCont.map { it.streamId }, fastCont.map { it.streamId })
        assertEquals(legacyMeta.keys, fastMeta.keys)
        assertEquals(legacyFav.map { it.streamId }, fastFav.map { it.streamId })
        assertEquals(legacyLive.map { it.streamId }, fastLive.map { it.streamId })
        assertEquals(listOf("1"), fastLive.map { it.streamId })
        assertTrue(fastMovies.none { it.categoryId == "m_blk" })
        assertTrue(fastSeries.none { it.categoryId == "s_blk" })
        assertTrue(fastMeta.values.none { it.categoryId == "s_blk" })
        assertTrue(fastMeta.isNotEmpty())
        assertTrue("Expected optimized load (${fastMs}ms) to beat legacy (${legacyMs}ms)", fastMs < legacyMs)

        // >900 blocked categories fallback stays under SQLite's 999 bind-parameter limit and never leaks.
        val manyBlocked = (1..1000).map { "fake_blk_$it" }.toSet() + "m_blk"
        val bigSnap = ParentalFilter.ParentalSnapshot(active = true, blockedMovies = manyBlocked)
        val bigRes = ParentalFilter.recentMovies(db, profileId, 18, bigSnap)
        assertEquals(18, bigRes.size)
        assertTrue(bigRes.none { it.categoryId == "m_blk" })
    }

    private fun collectTexts(view: View): List<String> {
        val out = ArrayList<String>()
        if (view is TextView && !view.text.isNullOrBlank()) out.add(view.text.toString())
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) out.addAll(collectTexts(view.getChildAt(i)))
        }
        return out
    }
}
