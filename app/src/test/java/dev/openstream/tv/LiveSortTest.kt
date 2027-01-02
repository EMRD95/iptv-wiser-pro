package dev.openstream.tv

import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.db.EpgEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.LiveCategoryEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.ProfileEntity
import dev.openstream.tv.data.db.RecentLiveEntity
import dev.openstream.tv.ui.MainActivity
import dev.openstream.tv.ui.adapters.ChannelAdapter
import dev.openstream.tv.ui.adapters.LiveRow
import dev.openstream.tv.ui.live.LiveEpgFilter
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LiveSortTest {

    private lateinit var app: OpenStreamApp
    private var profileId: Long = 0L

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        val db = app.container.db
        val prefs = app.container.prefs
        prefs.liveSort = LiveEpgFilter.SORT_DEFAULT
        prefs.hideLiveWithoutEpg = false
        prefs.parentalEnabled = false
        prefs.restrictedCategories = emptySet()

        profileId = db.profileDao().insert(
            ProfileEntity(name = "Sort Test", type = "xtream", serverUrl = "http://sort.invalid", status = "Active")
        )
        prefs.activeProfileId = profileId

        db.liveDao().insertCategories(
            listOf(
                LiveCategoryEntity(profileId = profileId, categoryId = "1", name = "General", position = 0),
                LiveCategoryEntity(profileId = profileId, categoryId = "99", name = "Adults", position = 1, restricted = true)
            )
        )
        db.liveDao().insertStreams(
            listOf(
                LiveStreamEntity(profileId = profileId, streamId = "c1", name = "Zebra TV", epgChannelId = "epg_z", categoryId = "1", num = 30, position = 0),
                LiveStreamEntity(profileId = profileId, streamId = "c2", name = "Alpha News", epgChannelId = "", categoryId = "1", num = 10, position = 1),
                LiveStreamEntity(profileId = profileId, streamId = "c3", name = "Middle Sport", epgChannelId = "epg_m", categoryId = "1", num = 0, position = 2),
                LiveStreamEntity(profileId = profileId, streamId = "c4", name = "Beta Kids", epgChannelId = "epg_b", categoryId = "1", num = 5, position = 3),
                LiveStreamEntity(profileId = profileId, streamId = "c5", name = "Adult Ch", epgChannelId = "epg_a", categoryId = "99", num = 1, position = 4, isAdult = true)
            )
        )
        val now = System.currentTimeMillis()
        db.epgDao().insertAll(
            listOf(
                EpgEntity(profileId = profileId, channelId = "epg_z", title = "Show Z", startUtc = now - 600_000, endUtc = now + 600_000),
                EpgEntity(profileId = profileId, channelId = "epg_b", title = "Show B", startUtc = now - 600_000, endUtc = now + 600_000)
            )
        )
        // Favorites added out of alphabetical and numerical order: Zebra (newest), Middle, Beta (oldest)
        db.favoriteDao().insert(FavoriteEntity(profileId = profileId, kind = "live", streamId = "c4", name = "Beta Kids", categoryId = "1", addedAt = 100L))
        db.favoriteDao().insert(FavoriteEntity(profileId = profileId, kind = "live", streamId = "c3", name = "Middle Sport", categoryId = "1", addedAt = 200L))
        db.favoriteDao().insert(FavoriteEntity(profileId = profileId, kind = "live", streamId = "c1", name = "Zebra TV", categoryId = "1", addedAt = 300L))
        db.recentLiveDao().upsert(RecentLiveEntity(profileId = profileId, streamId = "c2", name = "Alpha News", categoryId = "1", watchedAt = 600L))
        db.recentLiveDao().upsert(RecentLiveEntity(profileId = profileId, streamId = "c1", name = "Zebra TV", categoryId = "1", watchedAt = 500L))
    }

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

    @Test
    fun liveEpgFilterSortsByDefaultNameAscAndDescWithEpgAndParental() = runBlocking {
        val db = app.container.db
        val prefs = app.container.prefs

        // Default order (position ASC)
        assertEquals(
            listOf("c1", "c2", "c3", "c4", "c5"),
            LiveEpgFilter.streamsPage(db, profileId, "1", 50, 0, epgOnly = false).map { it.streamId } +
                LiveEpgFilter.streamsPage(db, profileId, "99", 50, 0, epgOnly = false).map { it.streamId }
        )

        // Alphabetical A-Z with Parental ON excludes adult category
        prefs.parentalEnabled = true
        val blocked = ParentalFilter.sqlBlockedArg(prefs, "live")
        assertEquals(
            listOf("Alpha News", "Beta Kids", "Middle Sport", "Zebra TV"),
            LiveEpgFilter.streamsPage(db, profileId, "", 50, 0, epgOnly = false, blockedCats = blocked, sort = LiveEpgFilter.SORT_NAME).map { it.name }
        )

        // Alphabetical Z-A with Parental ON excludes adult category
        assertEquals(
            listOf("Zebra TV", "Middle Sport", "Beta Kids", "Alpha News"),
            LiveEpgFilter.streamsPage(db, profileId, "", 50, 0, epgOnly = false, blockedCats = blocked, sort = LiveEpgFilter.SORT_NAME_DESC).map { it.name }
        )

        // EPG-only + sorted A-Z returns only channels with real EPG programs
        assertEquals(
            listOf("Beta Kids", "Zebra TV"),
            LiveEpgFilter.streamsPage(db, profileId, "", 50, 0, epgOnly = true, blockedCats = blocked, sort = LiveEpgFilter.SORT_NAME).map { it.name }
        )

        // Search honors sort & parental
        assertEquals(
            listOf("Zebra TV", "Middle Sport", "Beta Kids"),
            LiveEpgFilter.search(db, profileId, " ", epgOnly = false, blockedCats = blocked, sort = LiveEpgFilter.SORT_NAME_DESC)
                .filter { it.streamId != "c2" }
                .map { it.name }
        )
    }

    @Test
    @Config(sdk = [33], qualifiers = "w1280dp-h720dp-land")
    fun liveFragmentSortButtonCyclesDefaultAscDescAndHidesRandomButton() {
        val activity = Robolectric.buildActivity(MainActivity::class.java, MainActivity.intent(app, MainActivity.TAB_LIVE)).setup().get()
        val categories = activity.findViewById<RecyclerView>(R.id.categories)
        val channels = activity.findViewById<RecyclerView>(R.id.channels)
        val sortBtn = activity.findViewById<View>(R.id.btnSortChannels)
        val sortIcon = activity.findViewById<View>(R.id.btnSortIcon)
        val sortLabel = activity.findViewById<TextView>(R.id.btnSortLabel)
        assertEquals(0, activity.resources.getIdentifier("btnRandomChannel", "id", activity.packageName))
        waitFor { categories.adapter != null && categories.adapter!!.itemCount >= 5 }

        // Select Favorites category (index 0: Favorites, Recent, All, General, Adults)
        categories.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        idle()

        fun channelNames(): List<String> {
            val adapter = channels.adapter as ChannelAdapter
            val field = ChannelAdapter::class.java.getDeclaredField("rows").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val rows = field.get(adapter) as List<LiveRow>
            return rows.filterIsInstance<LiveRow.Stream>().map { it.entity.name }
        }

        // Initial state: Default (unselected, icon visible, label hidden, addedAt DESC)
        waitFor { channelNames().size == 3 }
        assertEquals(false, sortBtn.isSelected)
        assertEquals(View.VISIBLE, sortIcon.visibility)
        assertEquals(View.GONE, sortLabel.visibility)
        assertEquals(listOf("Zebra TV", "Middle Sport", "Beta Kids"), channelNames())

        // Click 1 -> Name (A-Z)
        sortBtn.performClick()
        idle()
        assertEquals(LiveEpgFilter.SORT_NAME, app.container.prefs.liveSort)
        assertEquals(true, sortBtn.isSelected)
        assertEquals(View.GONE, sortIcon.visibility)
        assertEquals(View.VISIBLE, sortLabel.visibility)
        assertEquals("A-Z", sortLabel.text.toString())
        waitFor { channelNames() == listOf("Beta Kids", "Middle Sport", "Zebra TV") }
        assertEquals(listOf("Beta Kids", "Middle Sport", "Zebra TV"), channelNames())

        // Click 2 -> Name (Z-A)
        sortBtn.performClick()
        idle()
        assertEquals(LiveEpgFilter.SORT_NAME_DESC, app.container.prefs.liveSort)
        assertEquals(true, sortBtn.isSelected)
        assertEquals("Z-A", sortLabel.text.toString())
        waitFor { channelNames() == listOf("Zebra TV", "Middle Sport", "Beta Kids") }
        assertEquals(listOf("Zebra TV", "Middle Sport", "Beta Kids"), channelNames())

        // Recent category (index 1) MUST preserve most-recently-watched order even when sort = name_desc!
        categories.findViewHolderForAdapterPosition(1)!!.itemView.performClick()
        idle()
        waitFor { channelNames().size == 2 }
        assertTrue(channelNames() == listOf("Alpha News", "Zebra TV"))

        // Click 3 -> back to Default (unselected, icon visible, label hidden)
        sortBtn.performClick()
        idle()
        assertEquals(LiveEpgFilter.SORT_DEFAULT, app.container.prefs.liveSort)
        assertEquals(false, sortBtn.isSelected)
        assertEquals(View.VISIBLE, sortIcon.visibility)
        assertEquals(View.GONE, sortLabel.visibility)
    }
}
