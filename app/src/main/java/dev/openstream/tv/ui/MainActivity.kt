package dev.openstream.tv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import dev.openstream.tv.BuildConfig
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.api.XtreamException
import dev.openstream.tv.data.repo.SyncState
import dev.openstream.tv.databinding.ActivityMainBinding
import dev.openstream.tv.ui.home.HomeFragment
import dev.openstream.tv.ui.live.LiveFragment
import dev.openstream.tv.ui.movies.MoviesFragment
import dev.openstream.tv.ui.profiles.ProfilesActivity
import dev.openstream.tv.ui.search.SearchFragment
import dev.openstream.tv.ui.series.SeriesFragment
import dev.openstream.tv.ui.settings.SettingsActivity
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SYNC = "start_sync"
        const val EXTRA_SKIP_AUTH = "skip_auth"
        const val EXTRA_TAB = "tab"
        const val TAB_HOME = 0
        const val TAB_LIVE = 1
        const val TAB_MOVIES = 2
        const val TAB_SERIES = 3
        const val TAB_SEARCH = 4

        fun intent(ctx: Context, tab: Int = TAB_HOME, sync: Boolean = false, skipAuth: Boolean = false): Intent =
            Intent(ctx, MainActivity::class.java)
                .putExtra(EXTRA_TAB, tab)
                .putExtra(EXTRA_SYNC, sync)
                .putExtra(EXTRA_SKIP_AUTH, skipAuth)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    private lateinit var b: ActivityMainBinding
    private val prefs by lazy { container.prefs }
    private val repo by lazy { container.repo }
    private var tabIndex = -1
    private var pendingSync = false
    private var pendingSkipAuth = false
    private var lastProfileId = 0L
    private var sidebarOpen = false
    private var syncBannerDismissed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // If re-launched from the TV/home launcher while PlayerActivity or DetailsActivity is already
        // alive in this task, close this duplicate launcher instance so the user returns right where they were.
        if (!isTaskRoot &&
            intent.action == Intent.ACTION_MAIN &&
            (intent.hasCategory(Intent.CATEGORY_LAUNCHER) || intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        ) {
            finish()
            return
        }
        if (prefs.activeProfileId == 0L) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        applyEdgeToEdgeInsets(b.root)

        setupCompactHeaderIfNeeded()
        setupHeaderActions()
        setupSidebar()
        b.btnSkipSync.setOnClickListener {
            syncBannerDismissed = true
            b.syncBanner.visibility = View.GONE
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (sidebarOpen) {
                    setSidebarVisible(false)
                } else if (tabIndex != TAB_HOME) {
                    selectTab(TAB_HOME)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        selectTab(intent.getIntExtra(EXTRA_TAB, TAB_HOME))
        pendingSync = intent.getBooleanExtra(EXTRA_SYNC, false)
        pendingSkipAuth = intent.getBooleanExtra(EXTRA_SKIP_AUTH, false)
        observeSync()
        refreshProfileLabel()
        if (pendingSync) startSync(skipAuth = pendingSkipAuth)
    }

    private fun setupCompactHeaderIfNeeded() {
        val wDp = resources.configuration.screenWidthDp
        val d = resources.displayMetrics.density
        if (wDp < 600) {
            b.appTitleText.visibility = View.GONE
            b.topBar.setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), 0)
            (b.headerTabs.layoutParams as? android.widget.LinearLayout.LayoutParams)?.marginEnd = (4 * d).toInt()
            listOf(b.tabSearch, b.tabHome, b.tabLive, b.tabMovies, b.tabSeries).forEach { tv ->
                tv.minWidth = 0
                tv.textSize = 11.5f
                tv.setPadding((6 * d).toInt(), 0, (6 * d).toInt(), 0)
            }
            b.tabSearch.text = ""
            b.tabSearch.setPadding((7 * d).toInt(), 0, (7 * d).toInt(), 0)
            listOf(b.btnSpeedTest, b.btnSync, b.btnProfile).forEach { btn ->
                btn.layoutParams = (btn.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
                    width = (32 * d).toInt()
                    height = (32 * d).toInt()
                    if (btn !== b.btnProfile) marginEnd = (5 * d).toInt()
                }
            }
        } else if (wDp < 840) {
            b.topBar.setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), 0)
            b.appTitleText.textSize = 15f
            listOf(b.tabSearch, b.tabHome, b.tabLive, b.tabMovies, b.tabSeries).forEach { tv ->
                tv.textSize = 12.5f
                tv.setPadding((9 * d).toInt(), 0, (9 * d).toInt(), 0)
            }
        }
    }

    private fun setupHeaderActions() {
        b.appTitle.setOnClickListener { selectTab(TAB_HOME) }
        b.tabSearch.setOnClickListener { selectTab(TAB_SEARCH) }
        b.tabHome.setOnClickListener { selectTab(TAB_HOME) }
        b.tabLive.setOnClickListener { selectTab(TAB_LIVE) }
        b.tabMovies.setOnClickListener { selectTab(TAB_MOVIES) }
        b.tabSeries.setOnClickListener { selectTab(TAB_SERIES) }

        b.btnSpeedTest.setOnClickListener { dev.openstream.tv.ui.common.SpeedTestDialog.show(this) }
        b.btnSync.setOnClickListener { startSync(skipAuth = false) }
        b.btnProfile.setOnClickListener { setSidebarVisible(!sidebarOpen) }
    }

    private fun setupSidebar() {
        b.sidebarVersion.text = "${getString(R.string.app_name)}  v${BuildConfig.VERSION_NAME}"
        b.sidebarScrim.setOnClickListener { setSidebarVisible(false) }
        b.btnCloseSidebar.setOnClickListener { setSidebarVisible(false) }
        b.sidebarProfileCard.setOnClickListener {
            setSidebarVisible(false)
            startActivity(Intent(this, ProfilesActivity::class.java))
        }
        b.btnSettings.setOnClickListener {
            setSidebarVisible(false)
            Nav.settings(this)
        }
        b.sidebarRefresh.setOnClickListener {
            setSidebarVisible(false)
            startSync(skipAuth = false)
        }
        b.sidebarSwitchPlaylist.setOnClickListener {
            setSidebarVisible(false)
            startActivity(Intent(this, ProfilesActivity::class.java))
        }
        b.sidebarMultiScreen.setOnClickListener {
            setSidebarVisible(false)
            Nav.multiScreen(this)
        }
        b.sidebarTvGuide.setOnClickListener {
            setSidebarVisible(false)
            Nav.epg(this, prefs.activeProfileId)
        }
        b.sidebarReminders.setOnClickListener {
            setSidebarVisible(false)
            dev.openstream.tv.ui.common.RemindersDialog.show(this, container.db, prefs.activeProfileId)
        }
    }

    private fun setSidebarVisible(visible: Boolean) {
        if (!::b.isInitialized) return
        sidebarOpen = visible
        b.sidebarScrim.visibility = if (visible) View.VISIBLE else View.GONE
        b.profileSidebar.visibility = if (visible) View.VISIBLE else View.GONE
        // Trap D-pad focus inside the open modal sidebar on Android TV.
        val focusMode = if (visible) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        b.content.descendantFocusability = focusMode
        b.topBar.descendantFocusability = focusMode
        if (visible) {
            refreshProfileLabel()
            b.btnSettings.requestFocus()
        } else {
            b.btnProfile.requestFocus()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SYNC, false)) {
            startSync(skipAuth = intent.getBooleanExtra(EXTRA_SKIP_AUTH, false))
        }
        selectTab(intent.getIntExtra(EXTRA_TAB, TAB_HOME))
    }

    override fun onResume() {
        super.onResume()
        if (!::b.isInitialized) return
        refreshProfileLabel()
        val activeId = prefs.activeProfileId
        if (activeId == 0L) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        if (lastProfileId != 0L && lastProfileId != activeId) {
            val current = tabIndex.coerceAtLeast(TAB_HOME)
            tabIndex = -1
            selectTab(current)
        }
        lastProfileId = activeId
    }

    fun selectTab(index: Int) {
        if (!::b.isInitialized) return
        if (index == tabIndex) return
        tabIndex = index
        val map: List<Pair<Int, TextView>> = listOf(
            TAB_HOME to b.tabHome,
            TAB_LIVE to b.tabLive,
            TAB_MOVIES to b.tabMovies,
            TAB_SERIES to b.tabSeries,
            TAB_SEARCH to b.tabSearch
        )
        map.forEach { (tabId, view) -> view.isSelected = tabId == index }

        val fragment: Fragment = when (index) {
            TAB_LIVE -> LiveFragment()
            TAB_MOVIES -> MoviesFragment()
            TAB_SERIES -> SeriesFragment()
            TAB_SEARCH -> SearchFragment()
            else -> HomeFragment()
        }
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)
            .replace(R.id.content, fragment)
            .commitAllowingStateLoss()
    }

    private fun refreshProfileLabel() {
        lifecycleScope.launch {
            val p = repo.activeProfile()
            b.profileName.text = p?.name ?: getString(R.string.settings_profiles)
            if (p != null && (p.type == "xtream" || p.type == "stalker")) {
                val parts = ArrayList<String>(3)
                if (p.status.isNotBlank()) parts.add(p.status)
                if (p.expDate > 0L) {
                    val ms = dev.openstream.tv.util.Format.epochSecondsToMillis(p.expDate)
                    parts.add(getString(R.string.profile_expires_short, dev.openstream.tv.util.Format.dateOnly(ms)))
                }
                if (p.maxConnections.isNotBlank()) {
                    parts.add(getString(R.string.profile_connections, p.activeCons.ifBlank { "0" }, p.maxConnections))
                }
                if (parts.isNotEmpty()) {
                    b.profileAccountMeta.text = parts.joinToString(" · ")
                    b.profileAccountMeta.visibility = View.VISIBLE
                } else {
                    b.profileAccountMeta.visibility = View.GONE
                }
            } else {
                b.profileAccountMeta.visibility = View.GONE
            }
        }
    }

    private fun observeSync() {
        lifecycleScope.launch {
            repo.syncState.collect { state ->
                when (state) {
                    is SyncState.Idle -> {
                        b.syncBanner.visibility = View.GONE
                    }
                    is SyncState.Running -> {
                        if (syncBannerDismissed) {
                            b.syncBanner.visibility = View.GONE
                            return@collect
                        }
                        b.syncBanner.visibility = View.VISIBLE
                        b.syncProgress.visibility = View.VISIBLE
                        val localizedPhase = when (state.phase) {
                            "Connecting" -> getString(R.string.sync_phase_connecting)
                            "Account" -> getString(R.string.sync_phase_account)
                            "Live categories" -> getString(R.string.sync_phase_live_categories)
                            "Live channels" -> getString(R.string.sync_phase_live_channels)
                            "Movie categories" -> getString(R.string.sync_phase_movie_categories)
                            "Movies" -> getString(R.string.sync_phase_movies)
                            "Series categories" -> getString(R.string.sync_phase_series_categories)
                            "Series" -> getString(R.string.sync_phase_series)
                            "Reading playlist" -> getString(R.string.sync_phase_reading_playlist)
                            "EPG" -> getString(R.string.sync_step_epg)
                            else -> state.phase
                        }
                        val detail = buildString {
                            append(localizedPhase)
                            when {
                                state.current > 0 -> append(" · %,d".format(state.current))
                                state.bytesRead > 0L -> append(" · %.1f MB".format(state.bytesRead / (1024.0 * 1024.0)))
                                else -> append("…")
                            }
                        }
                        b.syncText.text = detail

                        val activeColor = androidx.core.content.ContextCompat.getColor(this@MainActivity, R.color.primaryLight)
                        val doneColor = android.graphics.Color.parseColor("#34D399")
                        val mutedColor = androidx.core.content.ContextCompat.getColor(this@MainActivity, R.color.textMuted)

                        fun stepLabel(baseRes: Int, count: Int): String =
                            if (count > 0) "${getString(baseRes)} (%,d)".format(count) else getString(baseRes)

                        b.syncLiveIcon.visibility = if (state.liveDone) View.VISIBLE else View.GONE
                        b.syncLiveStep.text = stepLabel(R.string.sync_step_live, state.liveCount)
                        b.syncLiveStep.setTextColor(
                            when {
                                state.liveDone -> doneColor
                                state.step == "live" -> activeColor
                                else -> mutedColor
                            }
                        )

                        b.syncMoviesIcon.visibility = if (state.moviesDone) View.VISIBLE else View.GONE
                        b.syncMoviesStep.text = stepLabel(R.string.sync_step_movies, state.moviesCount)
                        b.syncMoviesStep.setTextColor(
                            when {
                                state.moviesDone -> doneColor
                                state.step == "movies" -> activeColor
                                else -> mutedColor
                            }
                        )

                        b.syncSeriesIcon.visibility = if (state.seriesDone) View.VISIBLE else View.GONE
                        b.syncSeriesStep.text = stepLabel(R.string.sync_step_series, state.seriesCount)
                        b.syncSeriesStep.setTextColor(
                            when {
                                state.seriesDone -> doneColor
                                state.step == "series" -> activeColor
                                else -> mutedColor
                            }
                        )

                        b.syncEpgStep.setTextColor(if (state.step == "epg") activeColor else mutedColor)
                    }
                    is SyncState.Done -> {
                        syncBannerDismissed = false
                        b.syncBanner.visibility = View.GONE
                        val msg = getString(R.string.sync_complete_summary, state.live, state.movies, state.series)
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        refreshProfileLabel()
                    }
                    is SyncState.Failed -> {
                        syncBannerDismissed = false
                        b.syncBanner.visibility = View.GONE
                        val detail = when {
                            state.message.contains("404") -> getString(R.string.login_error_404)
                            state.message.contains("403") -> getString(R.string.login_error_403)
                            state.message.contains("auth", ignoreCase = true) ||
                                state.message.contains("invalid", ignoreCase = true) -> getString(R.string.login_invalid_credentials)
                            else -> getString(R.string.error_generic) + " " + state.message
                        }
                        Toast.makeText(this@MainActivity, detail, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    fun startSync(skipAuth: Boolean = false) {
        val id = prefs.activeProfileId
        if (id == 0L) return
        syncBannerDismissed = false
        lifecycleScope.launch {
            repo.sync(id, includeEpg = true, skipAuth = skipAuth)
        }
    }
}
