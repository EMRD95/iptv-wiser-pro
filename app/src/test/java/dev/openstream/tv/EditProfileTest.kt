package dev.openstream.tv

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dev.openstream.tv.data.api.StalkerConfig
import dev.openstream.tv.data.db.ContinueWatchingEntity
import dev.openstream.tv.data.db.FavoriteEntity
import dev.openstream.tv.data.db.LiveCategoryEntity
import dev.openstream.tv.data.db.RecentLiveEntity
import dev.openstream.tv.ui.LoginActivity
import dev.openstream.tv.ui.profiles.ProfilesActivity
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EditProfileTest {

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

    private suspend fun seedUserData(profileId: Long) {
        val db = app.container.db
        db.favoriteDao().insert(FavoriteEntity(profileId = profileId, kind = "live", streamId = "101", name = "Fav Ch"))
        db.continueDao().upsert(ContinueWatchingEntity(profileId = profileId, kind = "movie", streamId = "201", title = "Movie 1", positionMs = 90_000L, durationMs = 3_600_000L))
        db.recentLiveDao().upsert(RecentLiveEntity(profileId = profileId, streamId = "101", name = "Fav Ch"))
        db.liveDao().insertCategories(listOf(LiveCategoryEntity(profileId = profileId, categoryId = "1", name = "News", position = 3, hidden = true, restricted = true)))
    }

    private suspend fun assertUserDataPreserved(profileId: Long) {
        val db = app.container.db
        assertEquals(1, db.favoriteDao().list(profileId, "live").size)
        assertEquals(90_000L, db.continueDao().find(profileId, "movie", "201")?.positionMs)
        assertEquals(1, db.recentLiveDao().list(profileId, 10).size)
        val cat = db.liveDao().categories(profileId).single()
        assertTrue(cat.hidden)
        assertTrue(cat.restricted)
        assertEquals(3, cat.position)
    }

    @Test
    fun updateXtreamPreservesUserDataAndDetectsCredentialChanges() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("username=alice") && path.contains("password=pw1") ->
                        MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active","exp_date":"1900000000","is_trial":"0","active_cons":"1","max_connections":"2","allowed_output_formats":["m3u8","ts"]},"server_info":{"timezone":"UTC"}}""")
                    path.contains("username=bob") && path.contains("password=pw2") ->
                        MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active","exp_date":"1950000000","is_trial":"0","active_cons":"0","max_connections":"4","allowed_output_formats":["ts"]},"server_info":{"timezone":"Europe/Paris"}}""")
                    else -> MockResponse().setBody("""{"user_info":{"auth":0}}""")
                }
            }
        }
        val repo = app.container.repo
        val created = repo.loginXtream("Old Name", baseUrl(), "alice", "pw1").getOrThrow()
        seedUserData(created.id)

        // Rename only -> needsSync = false, ID and all user data preserved.
        val renamed = repo.updateXtream(created.id, "Salon TV", baseUrl(), "alice", "pw1").getOrThrow()
        assertEquals(created.id, renamed.profile.id)
        assertEquals("Salon TV", renamed.profile.name)
        assertFalse(renamed.needsSync)
        assertUserDataPreserved(created.id)

        // Bad credentials -> fails cleanly without mutating existing profile!
        assertTrue(repo.updateXtream(created.id, "Broken", baseUrl(), "alice", "wrong").isFailure)
        assertEquals("Salon TV", app.container.db.profileDao().byId(created.id)?.name)

        // Valid credential change -> needsSync = true, ID and user data still preserved!
        val changed = repo.updateXtream(created.id, "Updated TV", baseUrl(), "bob", "pw2").getOrThrow()
        assertEquals(created.id, changed.profile.id)
        assertEquals("Updated TV", changed.profile.name)
        assertEquals("bob", changed.profile.username)
        assertEquals("4", changed.profile.maxConnections)
        assertTrue(changed.needsSync)
        assertUserDataPreserved(created.id)
    }

    @Test
    fun updateStalkerEvictsCachedClientAndPreservesUserData() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.contains("action=handshake") -> MockResponse().setBody("""{"js":{"token":"TOK_EDIT"}}""")
                    path.contains("action=get_profile") -> MockResponse().setBody("""{"js":{"status":0,"blocked":0,"default_timezone":"Europe/Amsterdam"}}""")
                    path.contains("action=get_main_info") -> MockResponse().setBody("""{"js":{"end_date":"2032-01-01"}}""")
                    else -> MockResponse().setBody("""{"js":{}}""")
                }
            }
        }
        val repo = app.container.repo
        val created = repo.loginStalker("MAG Old", baseUrl() + "/portal.php", "00:1A:79:11:22:33", stbModel = "MAG250").getOrThrow()
        seedUserData(created.id)
        val oldClient = repo.stalkerClient(created)

        // Rename only -> needsSync = false, cached client evicted/replaced.
        val renamed = repo.updateStalker(
            profileId = created.id,
            name = "MAG Salon",
            portalUrl = baseUrl() + "/portal.php",
            macAddress = "00:1A:79:11:22:33",
            stbModel = "MAG250"
        ).getOrThrow()
        assertEquals("MAG Salon", renamed.profile.name)
        assertFalse(renamed.needsSync)
        assertNotSame(oldClient, repo.stalkerClient(renamed.profile))
        assertUserDataPreserved(created.id)

        // Updating MAC + device IDs + STB model -> needsSync = true, persisted in StalkerConfig.
        val updated = repo.updateStalker(
            profileId = created.id,
            name = "MAG Updated",
            portalUrl = baseUrl() + "/portal.php",
            macAddress = "00-1a-79-44-55-66",
            serialNumber = "SN77",
            deviceId = "DEV1",
            deviceId2 = "DEV2",
            signature = "SIG9",
            stbModel = "MAG524"
        ).getOrThrow()
        assertEquals("00:1A:79:44:55:66", updated.profile.username)
        assertTrue(updated.needsSync)
        val cfg = StalkerConfig.fromJson(updated.profile.password)
        assertEquals("SN77", cfg.serialNumber)
        assertEquals("DEV1", cfg.deviceId)
        assertEquals("DEV2", cfg.deviceId2)
        assertEquals("SIG9", cfg.signature)
        assertEquals("MAG524", cfg.stbModel)
        assertUserDataPreserved(created.id)
    }

    @Test
    fun updateM3uUrlAndFilePreserveOldFileOnErrorAndDetectChanges() = runBlocking {
        val m3uV1 = "#EXTM3U\n#EXTINF:-1 group-title=\"News\",Ch1\nhttp://s.invalid/1.ts\n"
        val m3uV2 = "#EXTM3U x-tvg-url=\"http://epg.invalid/v2.xml\"\n#EXTINF:-1 group-title=\"News\",Ch2\nhttp://s.invalid/2.ts\n"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1.m3u" -> MockResponse().setBody(m3uV1)
                "/v2.m3u" -> MockResponse().setBody(m3uV2)
                "/bad.m3u" -> MockResponse().setBody("#EXTM3U\n")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val repo = app.container.repo

        // M3U URL edit flow
        val urlProfile = repo.importM3uUrl("List 1", baseUrl() + "/v1.m3u").getOrThrow()
        seedUserData(urlProfile.id)
        val renamedUrl = repo.updateM3uUrl(urlProfile.id, "List Renamed", baseUrl() + "/v1.m3u").getOrThrow()
        assertFalse(renamedUrl.needsSync)
        assertEquals("List Renamed", renamedUrl.profile.name)

        // Broken replacement URL (empty playlist & HTTP 404) must fail without corrupting old playlist file!
        assertTrue(repo.updateM3uUrl(urlProfile.id, "Bad", baseUrl() + "/bad.m3u").isFailure)
        assertTrue(repo.updateM3uUrl(urlProfile.id, "Missing", baseUrl() + "/missing.m3u").isFailure)
        val localFile = File(app.filesDir, "playlists/profile_${urlProfile.id}.m3u")
        assertTrue(localFile.readText().contains("Ch1"))

        val updatedUrl = repo.updateM3uUrl(urlProfile.id, "List V2", baseUrl() + "/v2.m3u").getOrThrow()
        assertTrue(updatedUrl.needsSync)
        assertEquals("http://epg.invalid/v2.xml", updatedUrl.profile.epgUrl)
        assertTrue(localFile.readText().contains("Ch2"))
        assertUserDataPreserved(urlProfile.id)

        // M3U File edit flow (rename without re-picking file keeps existing file intact!)
        val fileProfile = repo.importM3uText("Local List", m3uV1, "file:local.m3u").getOrThrow()
        val renamedFile = repo.updateM3uFile(fileProfile.id, "Local Renamed", content = null).getOrThrow()
        assertFalse(renamedFile.needsSync)
        assertEquals("Local Renamed", renamedFile.profile.name)
        assertTrue(File(app.filesDir, "playlists/profile_${fileProfile.id}.m3u").readText().contains("Ch1"))

        val replacedFile = repo.updateM3uFile(fileProfile.id, "Local V2", content = m3uV2, sourceLabel = "file:v2.m3u").getOrThrow()
        assertTrue(replacedFile.needsSync)
        assertEquals("file:v2.m3u", replacedFile.profile.m3uUrl)
        assertTrue(File(app.filesDir, "playlists/profile_${fileProfile.id}.m3u").readText().contains("Ch2"))
    }

    @Test
    fun longPressOnProfilesShowsEditAndDeleteAndOpensPreFilledEditor() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setBody("""{"user_info":{"auth":1,"status":"Active","exp_date":"1900000000"},"server_info":{"timezone":"UTC"}}""")
        }
        val repo = app.container.repo
        val p = repo.loginXtream("Bedroom TV", baseUrl(), "alice", "pw1").getOrThrow()
        app.container.prefs.activeProfileId = p.id

        // 1. ProfilesActivity long-press shows Edit / Delete menu -> Edit launches LoginActivity with EXTRA_EDIT_PROFILE_ID!
        val profAct = Robolectric.buildActivity(ProfilesActivity::class.java).setup().get()
        val profList = profAct.findViewById<RecyclerView>(R.id.profiles)
        waitFor { profList.adapter != null && profList.adapter!!.itemCount == 1 }
        val row = profList.findViewHolderForAdapterPosition(0)!!.itemView
        row.performLongClick()
        idle()
        val dlg = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertEquals(2, dlg.listView.adapter.count)
        assertEquals(app.getString(R.string.edit), dlg.listView.adapter.getItem(0).toString())
        assertEquals(app.getString(R.string.delete), dlg.listView.adapter.getItem(1).toString())
        dlg.listView.performItemClick(dlg.listView.getChildAt(0), 0, 0)
        idle()
        val started = shadowOf(profAct).nextStartedActivity
        assertEquals(p.id, started.getLongExtra(LoginActivity.EXTRA_EDIT_PROFILE_ID, 0L))

        // 2. LoginActivity launched in edit mode pre-fills Xtream fields, hides tabs, and renames in place!
        val editAct = Robolectric.buildActivity(LoginActivity::class.java, started).setup().get()
        waitFor { editAct.findViewById<EditText>(R.id.xtreamName).text.toString() == "Bedroom TV" }
        assertEquals(View.GONE, editAct.findViewById<View>(R.id.tabs).visibility)
        assertEquals(baseUrl(), editAct.findViewById<EditText>(R.id.xtreamServer).text.toString())
        assertEquals("alice", editAct.findViewById<EditText>(R.id.xtreamUser).text.toString())
        assertEquals("pw1", editAct.findViewById<EditText>(R.id.xtreamPass).text.toString())
        assertEquals(app.getString(R.string.save), editAct.findViewById<Button>(R.id.submitBtn).text.toString())

        editAct.findViewById<EditText>(R.id.xtreamName).setText("Living Room TV")
        editAct.findViewById<View>(R.id.submitBtn).performClick()
        waitFor { editAct.isFinishing }
        assertEquals("Living Room TV", app.container.db.profileDao().byId(p.id)?.name)

        // 3. LoginActivity Profiles tab long-press -> Edit enters inline edit mode -> Back returns to Profiles tab!
        val loginAct = Robolectric.buildActivity(
            LoginActivity::class.java,
            Intent(app, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_ADD_ONLY, true)
        ).setup().get()
        val tabs = loginAct.findViewById<RecyclerView>(R.id.tabs)
        waitFor { tabs.adapter != null && tabs.adapter!!.itemCount == 5 }
        tabs.findViewHolderForAdapterPosition(4)!!.itemView.performClick()
        idle()
        val loginProfiles = loginAct.findViewById<RecyclerView>(R.id.profilesList)
        waitFor { loginProfiles.adapter != null && loginProfiles.adapter!!.itemCount == 1 }
        loginProfiles.findViewHolderForAdapterPosition(0)!!.itemView.performLongClick()
        idle()
        val inlineDlg = ShadowAlertDialog.getLatestDialog() as AlertDialog
        inlineDlg.listView.performItemClick(inlineDlg.listView.getChildAt(0), 0, 0)
        idle()
        assertEquals(View.VISIBLE, loginAct.findViewById<View>(R.id.groupXtream).visibility)
        assertEquals(View.GONE, loginAct.findViewById<View>(R.id.tabs).visibility)
        loginAct.onBackPressedDispatcher.onBackPressed()
        idle()
        assertEquals(View.VISIBLE, loginAct.findViewById<View>(R.id.groupProfiles).visibility)
        assertEquals(View.VISIBLE, loginAct.findViewById<View>(R.id.tabs).visibility)
        assertEquals(View.VISIBLE, loginAct.findViewById<View>(R.id.profilesList).visibility)
    }
}
