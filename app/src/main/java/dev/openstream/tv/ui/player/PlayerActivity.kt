package dev.openstream.tv.ui.player

import dev.openstream.tv.ui.applyCutoutInsets

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.core.content.ContextCompat
import coil.load
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.api.XtreamClient
import dev.openstream.tv.data.db.ContinueWatchingEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.databinding.ActivityPlayerBinding
import dev.openstream.tv.ui.adapters.ChannelAdapter
import dev.openstream.tv.ui.common.Dialogs
import dev.openstream.tv.ui.common.ToastHelper
import dev.openstream.tv.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity(), PlayerEngine.Callback {

    companion object {
        const val EXTRA_KIND = "kind"
        const val KIND_LIVE = "live"
        const val KIND_MOVIE = "movie"
        const val KIND_EPISODE = "episode"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_STREAM_ID = "stream_id"
        const val EXTRA_SERIES_ID = "series_id"
        const val EXTRA_SEASON = "season"
        const val EXTRA_EPISODE = "episode"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SUBTITLE = "subtitle"
        const val EXTRA_ICON = "icon"
        const val EXTRA_CATEGORY_ID = "category_id"
        const val EXTRA_EPG_CHANNEL_ID = "epg_channel_id"
        const val EXTRA_RESUME_MS = "resume_ms"
        const val EXTRA_URL = "url"
        const val EXTRA_URL_RESOLVED = "url_resolved"
        const val EXTRA_RANDOM_MODE = "random_mode"
        const val EXTRA_RANDOM_SCOPE_ALL = "random_scope_all"
        const val EXTRA_START_PORTRAIT = "start_portrait"
        private const val STATE_RESUME_MS = "state_resume_ms"
        private const val STATE_PLAY_WHEN_READY = "state_play_when_ready"
        private const val ACTION_PIP_CONTROL = "dev.openstream.tv.PIP_CONTROL"
        private const val EXTRA_PIP_CMD = "pip_cmd"
        private const val PIP_CMD_PLAY_PAUSE = 1
        private const val PIP_CMD_NEXT = 2
        private const val CENTER_MUTE_HOLD_MS = 2_500L
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"

        fun intent(
            ctx: Context,
            kind: String,
            profileId: Long,
            streamId: String,
            title: String = "",
            subtitle: String = "",
            icon: String = "",
            categoryId: String = "",
            epgChannelId: String = "",
            seriesId: String = "",
            season: Int = 0,
            episode: Int = 0,
            resumeMs: Long = 0,
            url: String = "",
            urlIsResolved: Boolean = false,
            randomMode: Boolean = false,
            randomScopeAll: Boolean = false,
            startPortrait: Boolean = false
        ): Intent {
            return Intent(ctx, PlayerActivity::class.java).apply {
                putExtra(EXTRA_KIND, kind)
                putExtra(EXTRA_PROFILE_ID, profileId)
                putExtra(EXTRA_STREAM_ID, streamId)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_ICON, icon)
                putExtra(EXTRA_CATEGORY_ID, categoryId)
                putExtra(EXTRA_EPG_CHANNEL_ID, epgChannelId)
                putExtra(EXTRA_SERIES_ID, seriesId)
                putExtra(EXTRA_SEASON, season)
                putExtra(EXTRA_EPISODE, episode)
                putExtra(EXTRA_RESUME_MS, resumeMs)
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_URL_RESOLVED, urlIsResolved)
                putExtra(EXTRA_RANDOM_MODE, randomMode)
                putExtra(EXTRA_RANDOM_SCOPE_ALL, randomScopeAll)
                putExtra(EXTRA_START_PORTRAIT, startPortrait)
            }
        }
    }

    private lateinit var b: ActivityPlayerBinding
    private val prefs by lazy { container.prefs }
    private val repo by lazy { container.repo }
    private val db by lazy { container.db }

    private var engine: PlayerEngine? = null
    private var kind: String = KIND_LIVE
    private var profileId: Long = 0L
    private var streamId: String = ""
    private var seriesId: String = ""
    private var season: Int = 0
    private var episodeNumber: Int = 0

    private var titleText: String = ""
    private var seriesNameText: String = ""
    private var subtitleText: String = ""
    private var iconUrl: String = ""
    private var categoryId: String = ""
    private var epgChannelId: String = ""
    private var directUrl: String = ""
    private var urlIsResolved: Boolean = false
    private var resolvedUrl: String = ""
    private var resumeMs: Long = 0L
    private var lastKnownPosMs: Long = 0L
    private var lastKnownDurMs: Long = 0L
    private var engineStreamId: String = ""
    private var playbackEnded: Boolean = false
    private var restoredFromSavedState: Boolean = false

    private var liveChannels: List<LiveStreamEntity> = emptyList()
    private var currentChannelIndex: Int = 0
    private var channelAdapter: ChannelAdapter? = null
    private var randomMode: Boolean = false
    private var randomScopeAll: Boolean = false
    private val shuffleQueue = ShuffleQueue()
    private val allShuffleQueue = ShuffleQueue()
    private val randomTimeline = ArrayList<LiveStreamEntity>()
    private var randomCursor: Int = -1
    private var allLiveCount: Int = 0
    private var lastAllOffset: Int = -1
    private var portraitMode: Boolean = false
    private var transitionActive: Boolean = false
    private var transitionFallbackRunnable: Runnable? = null
    private var zapJob: kotlinx.coroutines.Job? = null
    private var peekJob: kotlinx.coroutines.Job? = null
    private var nextPeek: Pair<LiveStreamEntity, Int>? = null
    private var prevPeek: Pair<LiveStreamEntity, Int>? = null
    private var activePeekDir: Int = 0
    private var pipReceiverRegistered = false
    private var volumeObserversRegistered = false
    private var inPipMode = false
    private var mutedAtMs = 0L
    private var mutedStreamVolume = -1
    private val audioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_PIP_CONTROL) return
            when (intent.getIntExtra(EXTRA_PIP_CMD, 0)) {
                PIP_CMD_PLAY_PAUSE -> togglePlayPause()
                PIP_CMD_NEXT -> if (isLive) playSibling(1)
            }
        }
    }

    // Android TV remotes (especially HDMI-CEC / Bluetooth soundbars) often intercept Volume +/-
    // in SystemUI before dispatchKeyEvent(), so observe both system volume broadcast and Settings.
    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_VOLUME_CHANGED) return
            val streamType = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
            if (streamType != android.media.AudioManager.STREAM_MUSIC) return
            if (muted && android.os.SystemClock.elapsedRealtime() - mutedAtMs > 250L) {
                setMuted(false, showToast = true)
            }
        }
    }

    private val volumeObserver = object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!muted || mutedStreamVolume < 0) return
            if (android.os.SystemClock.elapsedRealtime() - mutedAtMs <= 250L) return
            val cur = runCatching { audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) }.getOrDefault(mutedStreamVolume)
            if (cur != mutedStreamVolume) {
                setMuted(false, showToast = true)
            }
        }
    }

    private var aspectMode: AspectMode = AspectMode.AUTO
    private var videoAspect: Float = 0f
    private var locked = false
    private var controlsVisible = true
    private var controlsFadingOut = false
    private var lastControlsAutoHideAtMs = 0L
    private var suppressNextCenterUp = false
    private var centerLongPressFired = false
    private var pendingShowControlsOnCenterUp = false
    private var muted = false
    private var errorShown = false
    private var playWhenReady = true
    private var lastUnlockPromptAt = 0L
    private var touchTrackingSeekBar = false
    private var lastUserSeekAtMs = 0L
    private var pendingDpadSeekMs = -1L
    private var seekOriginMs = -1L
    private var seekKeyActive = false
    private val dpadSeekRunnable = Runnable {
        commitProgressiveSeek()
    }
    private val hideSeekHintRunnable = Runnable {
        b.seekDeltaHint.visibility = View.GONE
    }
    private val centerLongPressRunnable = Runnable {
        centerLongPressFired = true
        pendingShowControlsOnCenterUp = false
        suppressNextCenterUp = true
        currentFocus?.isPressed = false
        currentFocus?.cancelLongPress()
        toggleMute()
    }
    private var speed: Float = 1f
    private var isLive = false

    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable {
        if (controlsVisible && !locked && !errorShown && b.channelPanel.visibility != View.VISIBLE) {
            lastControlsAutoHideAtMs = System.currentTimeMillis()
            setControlsVisible(false, animate = true)
        }
    }
    private var positionJob: kotlinx.coroutines.Job? = null
    private var netSpeedJob: kotlinx.coroutines.Job? = null
    private var netSpeedSupported: Boolean = true
    private var playbackJob: kotlinx.coroutines.Job? = null
    private var watchdogJob: kotlinx.coroutines.Job? = null
    private var epgJob: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)
        applyCutoutInsets(b.overlay)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        portraitMode = intent.getBooleanExtra(EXTRA_START_PORTRAIT, false) && !isTvDevice()
        requestedOrientation = when {
            isTvDevice() -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            portraitMode -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        kind = intent.getStringExtra(EXTRA_KIND) ?: KIND_LIVE
        profileId = intent.getLongExtra(EXTRA_PROFILE_ID, 0L)
        streamId = intent.getStringExtra(EXTRA_STREAM_ID) ?: ""
        seriesId = intent.getStringExtra(EXTRA_SERIES_ID) ?: ""
        season = intent.getIntExtra(EXTRA_SEASON, 0)
        episodeNumber = intent.getIntExtra(EXTRA_EPISODE, 0)
        titleText = intent.getStringExtra(EXTRA_TITLE) ?: ""
        subtitleText = intent.getStringExtra(EXTRA_SUBTITLE) ?: ""
        iconUrl = intent.getStringExtra(EXTRA_ICON) ?: ""
        categoryId = intent.getStringExtra(EXTRA_CATEGORY_ID) ?: ""
        epgChannelId = intent.getStringExtra(EXTRA_EPG_CHANNEL_ID) ?: ""
        directUrl = intent.getStringExtra(EXTRA_URL) ?: ""
        urlIsResolved = intent.getBooleanExtra(EXTRA_URL_RESOLVED, false)
        resumeMs = intent.getLongExtra(EXTRA_RESUME_MS, 0L)
        if (savedInstanceState != null) {
            val savedPos = savedInstanceState.getLong(STATE_RESUME_MS, 0L)
            if (savedPos > 0L) {
                resumeMs = savedPos
                lastKnownPosMs = savedPos
                restoredFromSavedState = true
            }
            playWhenReady = savedInstanceState.getBoolean(STATE_PLAY_WHEN_READY, true)
        }
        randomMode = intent.getBooleanExtra(EXTRA_RANDOM_MODE, false)
        randomScopeAll = intent.getBooleanExtra(EXTRA_RANDOM_SCOPE_ALL, false)

        isLive = kind == KIND_LIVE
        aspectMode = AspectMode.from(prefs.aspectRatio)
        speed = prefs.playbackSpeed

        b.seekRow.visibility = if (isLive) View.GONE else View.VISIBLE
        b.nowNext.visibility = if (isLive) View.VISIBLE else View.GONE
        b.btnPrev.visibility = if (isLive) View.VISIBLE else View.GONE
        b.btnNext.visibility = if (isLive || kind == KIND_EPISODE) View.VISIBLE else View.GONE
        b.btnRandom.visibility = if (isLive) View.VISIBLE else View.GONE
        b.btnChannels.visibility = if (isLive) View.VISIBLE else View.GONE
        b.btnEpg.visibility = if (isLive) View.VISIBLE else View.GONE
        b.btnRotate.visibility = if (!isTvDevice()) View.VISIBLE else View.GONE
        b.btnPip.visibility = if (supportsPip()) View.VISIBLE else View.GONE
        b.mpvSubtitleView.textSize = MpvOptions.effectiveSubtitleSizeSp(prefs.subtitleSizeSp, isTvDevice())
        b.exoView.isFocusable = false
        b.mpvView.isFocusable = false
        b.seekBar.keyProgressIncrement = 10
        applySubtitleStyle()
        updateRandomIcon()
        updateRotateIcon()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val now = System.currentTimeMillis()
                when {
                    b.channelPanel.visibility == View.VISIBLE -> {
                        b.channelPanel.visibility = View.GONE
                        setControlsVisible(true)
                        b.btnChannels.requestFocus()
                    }
                    controlsVisible && !errorShown && !locked -> {
                        setControlsVisible(false, animate = true)
                    }
                    controlsFadingOut || (now - lastControlsAutoHideAtMs) < 650L -> {
                        // Swallow Back pressed right as controls were fading out to avoid unintended exit.
                        lastControlsAutoHideAtMs = 0L
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        registerPipReceiverIfNeeded()
        setupClicks()
        b.playerRoot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyAspect() }
        // Focus Play immediately so Android TV remotes work from the very first frame without waiting for auto-hide.
        b.root.post {
            if (controlsVisible && !locked && !errorShown && b.channelPanel.visibility != View.VISIBLE) {
                b.btnPlay.requestFocus()
            }
        }

        lifecycleScope.launch { prepareStream() }
    }

    // -----------------------------------------------------------------------
    // Data loading
    // -----------------------------------------------------------------------

    private suspend fun prepareStream() {
        val profile = if (profileId > 0) db.profileDao().byId(profileId) else null
            ?: repo.activeProfile()
        if (profile == null) {
            finish()
            return
        }
        profileId = profile.id

        when (kind) {
            KIND_LIVE -> {
                val stream = db.liveDao().byStreamId(profileId, streamId)
                if (stream != null) {
                    if (titleText.isBlank()) titleText = stream.name
                    if (iconUrl.isBlank()) iconUrl = stream.icon
                    if (categoryId.isBlank()) categoryId = stream.categoryId
                    if (epgChannelId.isBlank()) epgChannelId = stream.epgChannelId
                    if (directUrl.isBlank()) directUrl = stream.url
                    val epgOnly = prefs.hideLiveWithoutEpg
                    val blocked = blockedLiveArg()
                    liveChannels = dev.openstream.tv.ui.live.LiveEpgFilter.streams(db, profileId, stream.categoryId, epgOnly, blocked)
                        .filter { it.categoryId == stream.categoryId }
                    if (liveChannels.none { it.streamId == stream.streamId } && !dev.openstream.tv.util.ParentalFilter.isLiveBlocked(db, profileId, prefs, stream)) {
                        liveChannels = listOf(stream) + liveChannels
                    }
                    allLiveCount = dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profileId, epgOnly, blocked)
                    if (liveChannels.size <= 1 && allLiveCount > 1) {
                        randomScopeAll = true
                    }
                    if (randomScopeAll && allLiveCount > 0) {
                        lastAllOffset = dev.openstream.tv.ui.live.LiveEpgFilter.streamOffset(db, profileId, stream, epgOnly, blocked)
                            .coerceIn(0, allLiveCount - 1)
                    }
                    currentChannelIndex = liveChannels.indexOfFirst { it.streamId == streamId }.coerceAtLeast(0)
                    if (randomMode) seedRandomOrigin()
                    prefetchAdjacentPeeks()
                }
                b.title.text = titleText
                b.subtitle.text = when {
                    subtitleText.isNotBlank() -> subtitleText
                    portraitMode -> getString(R.string.player_surf_hint)
                    else -> ""
                }
                if (needsParentalCheck()) {
                    askPinThenPlay()
                } else {
                    startPlayback(resumeOverride = 0L)
                }
                loadNowNext()
            }
            KIND_MOVIE -> {
                val movie = db.movieDao().byStreamId(profileId, streamId)
                if (movie != null) {
                    if (titleText.isBlank()) titleText = movie.name
                    if (iconUrl.isBlank()) iconUrl = movie.icon
                    if (categoryId.isBlank()) categoryId = movie.categoryId
                }
                b.title.text = titleText
                b.subtitle.text = subtitleText
                val saved = if (resumeMs > 0) resumeMs else db.continueDao().find(profileId, "movie", streamId)?.takeIf { !it.completed }?.positionMs ?: 0L
                if (needsParentalCheck()) {
                    askPinThenPlay { askResumeOrPlay(saved) }
                } else {
                    askResumeOrPlay(saved)
                }
            }
            KIND_EPISODE -> {
                val ep = db.episodeDao().byEpisodeId(profileId, streamId)
                if (ep != null) {
                    if (titleText.isBlank()) titleText = ep.title
                    if (seriesId.isBlank()) seriesId = ep.seriesId
                    if (season == 0) season = ep.season
                    if (episodeNumber == 0) episodeNumber = ep.episode
                    if (iconUrl.isBlank()) iconUrl = ep.icon
                }
                val series = if (seriesId.isNotBlank()) db.seriesDao().bySeriesId(profileId, seriesId) else null
                seriesNameText = series?.name?.ifBlank { subtitleText } ?: subtitleText
                updateEpisodeHeader()
                val saved = if (resumeMs > 0) resumeMs else db.continueDao().find(profileId, "episode", streamId)?.takeIf { !it.completed }?.positionMs ?: 0L
                if (needsParentalCheck()) {
                    askPinThenPlay { askResumeOrPlay(saved) }
                } else {
                    askResumeOrPlay(saved)
                }
            }
        }
        updateFavoriteIcon()
        if (isLive) loadNowNext()
    }

    private fun blockedLiveArg(): List<String>? =
        if (dev.openstream.tv.util.ParentalFilter.isActive(prefs)) {
            dev.openstream.tv.util.ParentalFilter.sqlBlockedArg(prefs, "live")
        } else null

    private suspend fun needsParentalCheck(): Boolean {
        if (!prefs.parentalEnabled) return false
        return try {
            dev.openstream.tv.util.ParentalFilter.isStreamIdBlocked(
                db = db,
                profileId = profileId,
                prefs = prefs,
                kind = kind,
                streamId = streamId,
                fallbackCategoryId = categoryId,
                seriesId = seriesId
            )
        } catch (_: Exception) {
            false
        }
    }

    private fun askPinThenPlay(onVerified: () -> Unit = { startPlayback(resumeOverride = 0L) }) {
        if (prefs.pin.isBlank()) {
            ToastHelper.show(this, getString(R.string.error_no_content))
            finish()
            return
        }
        Dialogs.input(
            this,
            getString(R.string.settings_parental_enter_pin),
            numeric = true,
            password = true,
            onCancel = { finish() }
        ) { pin ->
            if (pin == prefs.pin) {
                onVerified()
            } else {
                ToastHelper.show(this, getString(R.string.settings_parental_wrong_pin))
                finish()
            }
        }
    }

    private fun askResumeOrPlay(savedMs: Long) {
        // Skip the redundant dialog when resuming explicitly (Continue Watching / Details Resume)
        // or when restoring playback after Activity recreation.
        if (restoredFromSavedState || resumeMs > 0L) {
            restoredFromSavedState = false
            startPlayback(resumeOverride = savedMs.coerceAtLeast(0L))
            return
        }
        if (savedMs > 60_000L) {
            val dialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.resume_playback_title)
                .setMessage(getString(R.string.details_resume, Format.duration(savedMs)))
                .setCancelable(false)
                .setPositiveButton(R.string.ok) { _, _ -> startPlayback(resumeOverride = savedMs) }
                .setNegativeButton(R.string.details_start_over) { _, _ -> startPlayback(resumeOverride = 0L) }
                .create()
            dialog.setOnShowListener {
                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.apply {
                    isFocusable = true
                    requestFocus()
                }
            }
            dialog.show()
        } else {
            startPlayback(resumeOverride = savedMs.coerceAtLeast(0L))
        }
    }

    // -----------------------------------------------------------------------
    // Playback
    // -----------------------------------------------------------------------

    private suspend fun buildUrl(): String? = withContext(Dispatchers.IO) {
        val profile = db.profileDao().byId(profileId) ?: return@withContext null
        if (profile.type == "stalker") {
            if (urlIsResolved && directUrl.isNotBlank()) return@withContext directUrl
            return@withContext repo.resolvePlayUrl(profile, kind, streamId, directUrl)
        }
        if (directUrl.isNotBlank()) return@withContext directUrl
        repo.resolvePlayUrl(profile, kind, streamId)
    }

    private fun startPlayback(resumeOverride: Long? = null, forceRecreate: Boolean = false) {
        playbackJob?.cancel()
        errorShown = false
        playbackEnded = false
        videoAspect = 0f
        b.errorPanel.visibility = View.GONE
        b.loading.visibility = View.VISIBLE
        updateStatusHud()
        val expectedStreamId = streamId
        playbackJob = lifecycleScope.launch {
            val profile = db.profileDao().byId(profileId)
            val resolvedLink = try {
                if (profile?.type == "stalker" && !(urlIsResolved && directUrl.isNotBlank())) {
                    repo.resolveStalkerPlayLink(profile, kind, streamId, directUrl)
                } else {
                    val u = buildUrl()
                    if (u.isNullOrBlank()) null else dev.openstream.tv.data.api.StalkerPlayLink(u)
                }
            } catch (e: Exception) {
                if (streamId != expectedStreamId) return@launch
                onError(e.message?.takeIf { it.isNotBlank() } ?: "No stream URL")
                return@launch
            }
            if (streamId != expectedStreamId) return@launch
            val url = resolvedLink?.url
            if (url.isNullOrBlank()) {
                onError("No stream URL")
                return@launch
            }
            resolvedUrl = url
            val externalSubs = resolvedLink.subtitles.map {
                ExternalSubtitle(url = it.url, language = it.language, label = it.label)
            }
            val liveMeta = if (kind == KIND_LIVE) {
                withContext(Dispatchers.IO) { db.liveDao().byStreamId(profileId, expectedStreamId) }
            } else null
            val ua = liveMeta?.userAgent?.ifBlank { null }
                ?: profile?.userAgent?.ifBlank { null }
                ?: prefs.userAgent.ifBlank { XtreamClient.DEFAULT_USER_AGENT }
            val headers = LinkedHashMap<String, String>()
            if (profile?.type == "stalker") {
                headers.putAll(repo.stalkerStreamHeaders(profile))
            }
            if (!liveMeta?.referer.isNullOrBlank()) {
                headers["Referer"] = liveMeta!!.referer
            }
            val drmType = liveMeta?.drmType ?: ""
            val drmKey = liveMeta?.drmKey ?: ""
            val manifestType = liveMeta?.manifestType ?: ""
            val enginePref = when (kind) {
                KIND_LIVE -> prefs.playerLive
                KIND_MOVIE -> prefs.playerMovies
                else -> prefs.playerSeries
            }
            val mpvAvailable = android.os.Build.VERSION.SDK_INT >= 26
            val startAt = (resumeOverride ?: 0L).coerceAtLeast(0L)
            val engineName = EngineSelector.resolve(
                preference = enginePref,
                url = url,
                drmType = drmType,
                drmKey = drmKey,
                manifestType = manifestType,
                mpvAvailable = mpvAvailable
            )
            // Reuse the running engine when zapping within the same engine (avoids Surface/libmpv teardown races).
            val reusable = engine?.takeIf { !forceRecreate && it.name == engineName }
            val activeEngine = if (reusable != null) {
                reusable
            } else {
                releaseEngine()
                EngineFactory.create(engineName, b.exoView, b.mpvView).also {
                    engine = it
                    it.callback = this@PlayerActivity
                }
            }

            b.exoView.visibility = if (activeEngine.name == "exo") View.VISIBLE else View.GONE
            b.mpvView.visibility = if (activeEngine.name == "mpv") View.VISIBLE else View.GONE
            b.mpvSubtitleView.text = ""
            b.mpvSubtitleView.visibility = View.GONE
            activeEngine.setAspect(aspectMode)
            applyAspect()
            activeEngine.setSpeed(speed)
            activeEngine.setMuted(muted)
            engineStreamId = ""
            activeEngine.setExternalSubtitles(externalSubs)
            activeEngine.prepare(url, ua, headers, startAt, isLive, prefs.bufferMs, drmType, drmKey, manifestType)
            playWhenReady = true
            updatePlayIcon()
            updateStatusHud()
            startNetSpeedUpdates()
            if (!isLive) startPositionUpdates()
            if (profile?.type == "stalker") startStalkerWatchdog(profile)
        }
    }

    private fun startStalkerWatchdog(profile: dev.openstream.tv.data.db.ProfileEntity) {
        watchdogJob?.cancel()
        watchdogJob = lifecycleScope.launch {
            while (isActive) {
                delay(60_000L)
                repo.sendStalkerWatchdog(profile, isLive)
            }
        }
    }

    private fun releaseEngine() {
        positionJob?.cancel()
        positionJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        engineStreamId = ""
        engine?.let {
            it.callback = null
            it.release()
        }
        engine = null
    }

    private fun startPositionUpdates() {
        positionJob?.cancel()
        positionJob = lifecycleScope.launch {
            while (isActive) {
                updatePositionUi()
                delay(500)
            }
        }
    }

    private fun updatePositionUi() {
        val e = engine ?: return
        if (touchTrackingSeekBar || System.currentTimeMillis() - lastUserSeekAtMs < 700L) return
        val pos = e.position()
        val dur = e.duration()
        if (pos > 0L) lastKnownPosMs = pos
        if (dur > 0L) lastKnownDurMs = dur
        val displayPos = if (pos > 0L) pos else lastKnownPosMs
        val displayDur = if (dur > 0L) dur else lastKnownDurMs
        if (displayDur > 0) {
            b.seekBar.max = 1000
            b.seekBar.progress = ((displayPos.toFloat() / displayDur.toFloat()) * 1000).toInt().coerceIn(0, 1000)
            b.posText.text = Format.duration(displayPos)
            b.durText.text = Format.duration(displayDur)
        } else {
            b.posText.text = Format.duration(displayPos)
            b.durText.text = "--:--"
        }
    }

    private fun applyAspect() {
        val isMpv = engine?.name == "mpv"
        val v = if (isMpv) b.mpvView else b.exoView
        AspectHelper.apply(
            view = v,
            mode = aspectMode,
            containerWidth = b.videoContainer.width.takeIf { it > 0 } ?: b.playerRoot.width,
            containerHeight = b.videoContainer.height.takeIf { it > 0 } ?: b.playerRoot.height,
            videoAspect = videoAspect,
            nativeFitHandlesAuto = !isMpv
        )
    }

    private fun cycleAspect() {
        val modes = AspectMode.entries
        val next = modes[(modes.indexOf(aspectMode) + 1) % modes.size]
        aspectMode = next
        prefs.aspectRatio = next.key
        engine?.setAspect(next)
        applyAspect()
        ToastHelper.show(this, getString(R.string.player_aspect) + ": " + next.key)
    }

    // -----------------------------------------------------------------------
    // Engine callbacks
    // -----------------------------------------------------------------------

    override fun onReady() {
        runOnUiThread {
            engineStreamId = streamId
            b.loading.visibility = View.GONE
            b.errorPanel.visibility = View.GONE
            errorShown = false
            updatePlayIcon()
            updateStatusHud()
            finishChannelTransition()
            if (isLive) recordRecentLive()
            if (controlsVisible && (currentFocus == null || currentFocus === b.overlay)) {
                b.btnPlay.requestFocus()
            }
            scheduleHide()
        }
    }

    override fun onPlayingChanged(isPlaying: Boolean) {
        runOnUiThread {
            updatePlayIcon()
            if (isPlaying) {
                b.loading.visibility = View.GONE
                updateStatusHud()
                scheduleHide()
            } else {
                saveProgress()
            }
            if (inPipMode) updatePipParams()
        }
    }

    override fun onError(message: String) {
        runOnUiThread {
            errorShown = true
            finishChannelTransition()
            b.loading.visibility = View.GONE
            b.errorPanel.visibility = View.VISIBLE
            updateStatusHud()
            b.errorBody.text = getString(R.string.player_error_body) + "\n" + message
            setControlsVisible(true)
            handler.removeCallbacks(hideRunnable)
        }
    }

    override fun onEnded() {
        runOnUiThread {
            if (kind == KIND_EPISODE || kind == KIND_MOVIE) {
                playbackEnded = true
                playWhenReady = false
                saveProgress(forceFinished = true)
                engine?.pause()
                updatePlayIcon()
                setControlsVisible(true)
                handler.removeCallbacks(hideRunnable)
            }
        }
    }

    override fun onTracksChanged() {
        // Tracks are queried lazily when the user opens the track picker.
    }

    override fun onSubtitleTextChanged(text: String) {
        runOnUiThread {
            if (inPipMode || engine?.name != "mpv" || text.isBlank()) {
                b.mpvSubtitleView.text = ""
                b.mpvSubtitleView.visibility = View.GONE
            } else {
                applySubtitleStyle()
                b.mpvSubtitleView.text = text
                b.mpvSubtitleView.visibility = View.VISIBLE
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun applySubtitleStyle() {
        val sizeSp = MpvOptions.effectiveSubtitleSizeSp(prefs.subtitleSizeSp, isTvDevice())
        val textColor = if (prefs.subtitleColor == "yellow") {
            android.graphics.Color.parseColor("#FFE066")
        } else {
            android.graphics.Color.WHITE
        }
        val bgColor = when (prefs.subtitleBgMode) {
            "solid" -> android.graphics.Color.BLACK
            "outline" -> android.graphics.Color.TRANSPARENT
            else -> android.graphics.Color.parseColor("#A6000000")
        }
        b.mpvSubtitleView.textSize = sizeSp
        b.mpvSubtitleView.setTextColor(textColor)
        when (prefs.subtitleBgMode) {
            "solid" -> b.mpvSubtitleView.setBackgroundColor(android.graphics.Color.BLACK)
            "outline" -> b.mpvSubtitleView.background = null
            else -> b.mpvSubtitleView.setBackgroundResource(R.drawable.bg_subtitle_pill)
        }
        val shadowRadius = if (prefs.subtitleBgMode == "outline") 10f else 4f
        b.mpvSubtitleView.setShadowLayer(shadowRadius, 0f, 2f, android.graphics.Color.BLACK)

        b.exoView.subtitleView?.let { sv ->
            sv.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sizeSp)
            val edge = if (prefs.subtitleBgMode == "outline") CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            sv.setStyle(
                CaptionStyleCompat(
                    textColor,
                    bgColor,
                    android.graphics.Color.TRANSPARENT,
                    edge,
                    android.graphics.Color.BLACK,
                    null
                )
            )
        }
    }

    override fun onVideoSizeChanged(aspect: Float) {
        if (aspect <= 0f || !aspect.isFinite()) return
        runOnUiThread {
            if (kotlin.math.abs(videoAspect - aspect) > 0.005f) {
                videoAspect = aspect
                applyAspect()
                if (inPipMode) updatePipParams()
            }
        }
    }

    // -----------------------------------------------------------------------
    // UI wiring
    // -----------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupClicks() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var velocityTracker: VelocityTracker? = null
        var dragStartX = 0f
        var dragStartY = 0f
        var draggingVertical = false
        var maxMove = 0f

        b.overlay.setOnTouchListener { _, event ->
            val h = (b.playerRoot.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    dragStartX = event.rawX
                    dragStartY = event.rawY
                    draggingVertical = false
                    maxMove = 0f
                    activePeekDir = 0
                    if (isLive && !locked && !inPipMode && !transitionActive) {
                        b.videoContainer.animate().cancel()
                        b.transitionCard.animate().cancel()
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = event.rawX - dragStartX
                    val dy = event.rawY - dragStartY
                    val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (dist > maxMove) maxMove = dist

                    if (isLive && !locked && !inPipMode && !transitionActive) {
                        if (!draggingVertical && kotlin.math.abs(dy) > touchSlop && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.15f) {
                            draggingVertical = true
                            b.channelPanel.visibility = View.GONE
                            setControlsVisible(false)
                        }
                        if (draggingVertical) {
                            val dir = if (dy < 0f) 1 else -1
                            if (dir != activePeekDir) {
                                activePeekDir = dir
                                bindPeekCard(dir)
                            }
                            // Real 1:1 coupled motion: current video moves out while incoming channel card follows finger in.
                            b.videoContainer.translationY = dy
                            b.transitionCard.visibility = View.VISIBLE
                            b.transitionCard.alpha = 1f
                            b.transitionProgress.visibility = View.GONE
                            b.transitionCard.translationY = if (dir > 0) h + dy else -h + dy
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.addMovement(event)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    if (draggingVertical) {
                        val dy = event.rawY - dragStartY
                        val dir = if (dy < 0f) 1 else -1
                        draggingVertical = false
                        val commit = event.actionMasked == MotionEvent.ACTION_UP &&
                            SwipePhysics.shouldCommit(dy, vy, h.toInt())
                        if (commit) {
                            commitVerticalSwipe(dir, alreadyDragging = true)
                        } else {
                            cancelVerticalSwipe(dir)
                        }
                    } else if (event.actionMasked == MotionEvent.ACTION_UP && maxMove < touchSlop) {
                        toggleControls()
                    }
                    true
                }
                else -> false
            }
        }
        b.btnBack.setOnClickListener { finish() }
        b.btnPlay.setOnClickListener { togglePlayPause() }
        b.btnPrev.setOnClickListener { playSibling(-1) }
        b.btnNext.setOnClickListener { playSibling(1) }
        b.btnRandom.setOnClickListener { toggleRandomMode() }
        b.btnRandom.setOnLongClickListener {
            chooseRandomScope()
            true
        }
        b.btnRotate.setOnClickListener { toggleOrientation() }
        b.btnPip.setOnClickListener { enterPipMode() }
        b.btnFav.setOnClickListener { toggleFavorite() }
        b.btnLock.setOnClickListener { setLocked(true) }
        b.btnInfo.setOnClickListener { showInfo() }
        b.btnAspect.setOnClickListener { cycleAspect() }
        b.btnAudio.setOnClickListener { chooseTrack(audio = true) }
        b.btnSubs.setOnClickListener { chooseTrack(audio = false) }
        b.btnSpeed.setOnClickListener { chooseSpeed() }
        b.btnChannels.setOnClickListener { showChannelPanel() }
        b.btnCloseChannels.setOnClickListener { b.channelPanel.visibility = View.GONE; setControlsVisible(true) }
        b.btnEpg.setOnClickListener { openEpg() }
        b.btnExternal.setOnClickListener { openExternal() }
        b.btnRetry.setOnClickListener { b.errorPanel.visibility = View.GONE; startPlayback(resumeOverride = safeResume(), forceRecreate = true) }
        b.btnSwitchEngine.setOnClickListener { switchEngine() }

        b.seekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || seekKeyActive) return
                val dur = engine?.duration() ?: 0L
                if (dur <= 0L) return
                val target = dur * progress / 1000L
                b.posText.text = Format.duration(target)
                if (touchTrackingSeekBar) {
                    val origin = if (seekOriginMs >= 0L) seekOriginMs else (engine?.position() ?: 0L)
                    showSeekPreview(target, origin)
                }
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {
                touchTrackingSeekBar = true
                seekOriginMs = engine?.position() ?: 0L
                handler.removeCallbacks(dpadSeekRunnable)
                handler.removeCallbacks(hideSeekHintRunnable)
                handler.removeCallbacks(hideRunnable)
            }

            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {
                touchTrackingSeekBar = false
                val dur = engine?.duration() ?: 0L
                if (dur > 0 && seekBar != null) {
                    val target = dur * seekBar.progress / 1000L
                    lastUserSeekAtMs = System.currentTimeMillis()
                    lastKnownPosMs = target
                    engine?.seekTo(target)
                }
                seekOriginMs = -1L
                handler.removeCallbacks(hideSeekHintRunnable)
                handler.postDelayed(hideSeekHintRunnable, 700L)
                scheduleHide()
            }
        })
    }

    private fun safeResume(): Long {
        return try {
            engine?.position() ?: resumeMs
        } catch (e: Exception) {
            0L
        }
    }

    private fun toggleControls() {
        if (locked) return
        setControlsVisible(!controlsVisible)
    }

    private fun setControlsVisible(visible: Boolean, animate: Boolean = false) {
        val bars = listOf(b.topScrim, b.topBar, b.bottomScrim, b.bottomBar)
        bars.forEach { it.animate().cancel() }
        controlsVisible = visible
        if (visible) {
            controlsFadingOut = false
            lastControlsAutoHideAtMs = 0L
            bars.forEach {
                it.alpha = if (animate) it.alpha else 1f
                it.visibility = View.VISIBLE
                if (animate) it.animate().alpha(1f).setDuration(180L).start()
            }
            b.btnPlay.requestFocus()
            scheduleHide()
        } else {
            currentFocus?.clearFocus()
            b.overlay.requestFocus()
            if (animate) {
                controlsFadingOut = true
                bars.forEachIndexed { idx, view ->
                    view.animate()
                        .alpha(0f)
                        .setDuration(260L)
                        .withEndAction {
                            if (!controlsVisible) {
                                view.visibility = View.GONE
                                view.alpha = 1f
                            }
                            if (idx == bars.lastIndex) controlsFadingOut = false
                        }
                        .start()
                }
            } else {
                controlsFadingOut = false
                bars.forEach {
                    it.alpha = 1f
                    it.visibility = View.GONE
                }
            }
        }
        updateMpvSubtitleMargin(visible)
        updateStatusHud()
    }

    private fun updateStatusHud() {
        val showHud = !inPipMode
        b.statusHud.visibility = if (showHud) View.VISIBLE else View.GONE
        if (!showHud) return
        val lp = b.statusHud.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            val topDp = if (controlsVisible) 70 else 18
            val topPx = (topDp * resources.displayMetrics.density).toInt()
            if (lp.topMargin != topPx) {
                lp.topMargin = topPx
                b.statusHud.layoutParams = lp
            }
        }
        val showSpeed = netSpeedSupported && !errorShown && (b.loading.visibility == View.VISIBLE || controlsVisible)
        b.netSpeedBadge.visibility = if (showSpeed && b.netSpeedBadge.text.isNotEmpty()) View.VISIBLE else View.GONE
        b.muteBadge.visibility = if (muted) View.VISIBLE else View.GONE
    }

    private fun startNetSpeedUpdates() {
        if (netSpeedJob?.isActive == true || inPipMode) return
        val uid = android.os.Process.myUid()
        var prevRx = android.net.TrafficStats.getUidRxBytes(uid)
        var prevTx = android.net.TrafficStats.getUidTxBytes(uid)
        if (prevRx < 0L || prevTx < 0L) {
            netSpeedSupported = false
            updateStatusHud()
            return
        }
        netSpeedSupported = true
        var prevAt = android.os.SystemClock.elapsedRealtime()
        b.netSpeedBadge.text = "↓ 0 KB/s  ↑ 0 KB/s"
        updateStatusHud()
        netSpeedJob = lifecycleScope.launch {
            while (isActive) {
                delay(1000)
                val now = android.os.SystemClock.elapsedRealtime()
                val rx = android.net.TrafficStats.getUidRxBytes(uid)
                val tx = android.net.TrafficStats.getUidTxBytes(uid)
                if (rx < 0L || tx < 0L) {
                    netSpeedSupported = false
                    updateStatusHud()
                    break
                }
                val dt = (now - prevAt).coerceAtLeast(1L)
                val rxRate = ((rx - prevRx).coerceAtLeast(0L) * 1000L) / dt
                val txRate = ((tx - prevTx).coerceAtLeast(0L) * 1000L) / dt
                prevRx = rx
                prevTx = tx
                prevAt = now
                b.netSpeedBadge.text = "↓ ${Format.netRate(rxRate)}  ↑ ${Format.netRate(txRate)}"
                updateStatusHud()
            }
        }
    }

    private fun stopNetSpeedUpdates() {
        netSpeedJob?.cancel()
        netSpeedJob = null
    }

    private fun updateMpvSubtitleMargin(controlsShown: Boolean) {
        val lp = b.mpvSubtitleView.layoutParams as? FrameLayout.LayoutParams ?: return
        val marginDp = if (controlsShown) 118 else 28
        val marginPx = (marginDp * resources.displayMetrics.density).toInt()
        if (lp.bottomMargin != marginPx) {
            lp.bottomMargin = marginPx
            b.mpvSubtitleView.layoutParams = lp
        }
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        if (engine?.isPlaying() == true && !locked && !errorShown) {
            handler.postDelayed(hideRunnable, 5_000)
        }
    }

    private fun registerVolumeObservers() {
        if (volumeObserversRegistered) return
        volumeObserversRegistered = true
        runCatching {
            ContextCompat.registerReceiver(
                this,
                volumeReceiver,
                IntentFilter(ACTION_VOLUME_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
        }
        runCatching {
            contentResolver.registerContentObserver(
                android.provider.Settings.System.CONTENT_URI,
                true,
                volumeObserver
            )
        }
    }

    private fun unregisterVolumeObservers() {
        if (!volumeObserversRegistered) return
        volumeObserversRegistered = false
        runCatching { unregisterReceiver(volumeReceiver) }
        runCatching { contentResolver.unregisterContentObserver(volumeObserver) }
    }

    private fun setMuted(value: Boolean, showToast: Boolean = true) {
        if (muted == value) return
        muted = value
        if (value) {
            mutedAtMs = android.os.SystemClock.elapsedRealtime()
            mutedStreamVolume = runCatching {
                audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            }.getOrDefault(-1)
        } else {
            mutedStreamVolume = -1
        }
        engine?.setMuted(value)
        updateStatusHud()
        if (showToast) {
            ToastHelper.show(this, getString(if (value) R.string.player_muted else R.string.player_unmuted))
        }
    }

    private fun toggleMute() {
        setMuted(!muted, showToast = true)
    }

    private fun togglePlayPause() {
        if (playbackEnded && !isLive) {
            playbackEnded = false
            playWhenReady = true
            startPlayback(resumeOverride = 0L)
            return
        }
        val e = engine ?: return
        if (e.isPlaying()) {
            playWhenReady = false
            e.pause()
        } else {
            playWhenReady = true
            e.play()
        }
        updatePlayIcon()
        scheduleHide()
    }

    private fun updatePlayIcon() {
        val playing = engine?.isPlaying() == true
        b.btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun setLocked(value: Boolean) {
        locked = value
        b.lockedOverlay.visibility = if (value) View.VISIBLE else View.GONE
        b.btnLock.setImageResource(if (value) R.drawable.ic_lock else R.drawable.ic_lock_open)
        if (value) {
            b.channelPanel.visibility = View.GONE
            setControlsVisible(false)
            b.topScrim.visibility = View.GONE
            b.topBar.visibility = View.GONE
            b.bottomScrim.visibility = View.GONE
            b.bottomBar.visibility = View.GONE
            b.lockedText.text = getString(R.string.player_locked)
            b.overlay.requestFocus()
        } else {
            b.lockedOverlay.visibility = View.GONE
            setControlsVisible(true)
        }
    }

    // -----------------------------------------------------------------------
    // Channel switching / episodes
    // -----------------------------------------------------------------------

    private fun activeVideoView(): View = if (engine?.name == "mpv") b.mpvView else b.exoView

    private fun toggleOrientation() {
        if (isTvDevice()) return
        portraitMode = !portraitMode
        requestedOrientation = if (portraitMode) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        updateRotateIcon()
        if (isLive && subtitleText.isBlank()) {
            b.subtitle.text = if (portraitMode) getString(R.string.player_surf_hint) else ""
        }
        ToastHelper.show(
            this,
            getString(if (portraitMode) R.string.player_vertical_mode else R.string.player_landscape_mode)
        )
    }

    private fun updateRotateIcon() {
        b.btnRotate.setColorFilter(
            ContextCompat.getColor(
                this,
                if (portraitMode) R.color.primaryLight else R.color.white
            )
        )
    }

    private fun currentLiveEntity(): LiveStreamEntity? {
        if (streamId.isBlank()) return null
        return liveChannels.firstOrNull { it.streamId == streamId }
            ?: LiveStreamEntity(
                profileId = profileId,
                streamId = streamId,
                name = titleText,
                icon = iconUrl,
                epgChannelId = epgChannelId,
                categoryId = categoryId,
                url = directUrl
            )
    }

    private fun seedRandomOrigin() {
        if (randomTimeline.isNotEmpty()) return
        currentLiveEntity()?.let {
            randomTimeline.add(it)
            randomCursor = 0
        }
    }

    private fun recordRandomForward(ch: LiveStreamEntity) {
        if (randomCursor >= 0 && randomCursor < randomTimeline.lastIndex &&
            randomTimeline[randomCursor + 1].streamId == ch.streamId
        ) {
            randomCursor++
            return
        }
        if (randomCursor >= 0 && randomTimeline.getOrNull(randomCursor)?.streamId == ch.streamId) {
            return
        }
        if (randomCursor >= 0 && randomCursor < randomTimeline.lastIndex) {
            randomTimeline.subList(randomCursor + 1, randomTimeline.size).clear()
        }
        randomTimeline.add(ch)
        if (randomTimeline.size > 200) {
            randomTimeline.removeAt(0)
        }
        randomCursor = randomTimeline.lastIndex
    }

    private fun prefetchAdjacentPeeks() {
        if (!isLive) return
        peekJob?.cancel()
        val snapMode = randomMode
        val snapScopeAll = randomScopeAll
        val snapCursor = randomCursor
        val snapTimelineSize = randomTimeline.size
        val snapChannelIdx = currentChannelIndex
        val snapStreamId = streamId
        val snapPrev = if (snapMode && snapCursor > 0 && snapCursor - 1 < snapTimelineSize) {
            randomTimeline[snapCursor - 1] to (snapCursor - 1)
        } else null
        val snapFwd = if (snapMode && snapCursor >= 0 && snapCursor < snapTimelineSize - 1) {
            randomTimeline[snapCursor + 1] to (snapCursor + 1)
        } else null
        peekJob = lifecycleScope.launch {
            val (nxt, prv, total) = withContext(Dispatchers.IO) {
                if (snapMode) {
                    if (snapFwd != null) {
                        Triple(snapFwd, snapPrev, allLiveCount)
                    } else if (snapScopeAll) {
                        val epgOnly = prefs.hideLiveWithoutEpg
                        val blocked = blockedLiveArg()
                        val count = if (allLiveCount > 0) allLiveCount else dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profileId, epgOnly, blocked)
                        if (count <= 1) return@withContext Triple(null, snapPrev, count)
                        val nextOff = allShuffleQueue.peekNext(count, lastAllOffset)
                        val n = dev.openstream.tv.ui.live.LiveEpgFilter.streamAtOffset(db, profileId, nextOff, epgOnly, blocked)?.let { it to nextOff }
                        Triple(n, snapPrev, count)
                    } else {
                        val list = liveChannels
                        if (list.size <= 1) return@withContext Triple(null, snapPrev, allLiveCount)
                        val nextIdx = shuffleQueue.peekNext(list.size, snapChannelIdx)
                        Triple(list.getOrNull(nextIdx)?.let { it to nextIdx }, snapPrev, allLiveCount)
                    }
                } else if (snapScopeAll) {
                    val epgOnly = prefs.hideLiveWithoutEpg
                    val blocked = blockedLiveArg()
                    val count = if (allLiveCount > 0) allLiveCount else dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profileId, epgOnly, blocked)
                    if (count <= 1) return@withContext Triple(null, null, count)
                    val cur = lastAllOffset.coerceIn(0, count - 1)
                    val nextOff = nextChannelIndex(cur, 1, count)
                    val prevOff = nextChannelIndex(cur, -1, count)
                    val n = dev.openstream.tv.ui.live.LiveEpgFilter.streamAtOffset(db, profileId, nextOff, epgOnly, blocked)?.let { it to nextOff }
                    val p = dev.openstream.tv.ui.live.LiveEpgFilter.streamAtOffset(db, profileId, prevOff, epgOnly, blocked)?.let { it to prevOff }
                    Triple(n, p, count)
                } else {
                    val list = liveChannels
                    if (list.size <= 1) return@withContext Triple(null, null, allLiveCount)
                    val nextIdx = nextChannelIndex(snapChannelIdx, 1, list.size)
                    val prevIdx = nextChannelIndex(snapChannelIdx, -1, list.size)
                    Triple(list.getOrNull(nextIdx)?.let { it to nextIdx }, list.getOrNull(prevIdx)?.let { it to prevIdx }, allLiveCount)
                }
            }
            if (snapMode != randomMode || snapScopeAll != randomScopeAll ||
                snapCursor != randomCursor || snapTimelineSize != randomTimeline.size ||
                (snapStreamId != streamId && !transitionActive)
            ) {
                return@launch
            }
            allLiveCount = total
            nextPeek = nxt
            prevPeek = prv
            if (activePeekDir != 0 && !transitionActive) {
                bindPeekCard(activePeekDir)
            }
        }
    }

    private fun bindPeekCard(dir: Int, overrideChannel: LiveStreamEntity? = null) {
        val ch = overrideChannel ?: if (dir > 0) nextPeek?.first else prevPeek?.first
        b.transitionDirLabel.text = getString(
            when {
                dir > 0 && randomMode -> R.string.player_random
                dir > 0 -> R.string.player_next
                else -> R.string.player_prev
            }
        )
        if (ch != null) {
            b.transitionName.text = ch.name
            b.transitionMeta.text = if (ch.num > 0) "#${ch.num}" else ""
            if (ch.icon.isBlank()) {
                b.transitionLogo.setImageResource(R.drawable.ic_tv)
            } else {
                b.transitionLogo.load(ch.icon) {
                    crossfade(false)
                    placeholder(R.drawable.ic_tv)
                    error(R.drawable.ic_tv)
                }
            }
        } else {
            b.transitionName.text = "…"
            b.transitionMeta.text = ""
            b.transitionLogo.setImageResource(R.drawable.ic_tv)
        }
    }

    private fun cancelVerticalSwipe(dir: Int) {
        val h = (b.playerRoot.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        val interp = FastOutSlowInInterpolator()
        activePeekDir = 0
        b.videoContainer.animate().cancel()
        b.videoContainer.animate()
            .translationY(0f)
            .setDuration(190L)
            .setInterpolator(interp)
            .start()
        b.transitionCard.animate().cancel()
        b.transitionCard.animate()
            .translationY(if (dir > 0) h else -h)
            .setDuration(190L)
            .setInterpolator(interp)
            .withEndAction {
                b.transitionCard.visibility = View.GONE
                b.transitionCard.translationY = 0f
                b.transitionProgress.visibility = View.GONE
            }
            .start()
    }

    private fun commitVerticalSwipe(dir: Int, alreadyDragging: Boolean, commitHistory: Boolean = true) {
        val peek = if (dir > 0) nextPeek else prevPeek
        if (peek == null) {
            // Fall back to async lookup if peek wasn't ready yet.
            cancelVerticalSwipe(dir)
            playSibling(dir)
            return
        }
        val (targetCh, targetIdx) = peek
        val h = (b.playerRoot.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        val interp = FastOutSlowInInterpolator()
        transitionActive = true
        activePeekDir = 0
        transitionFallbackRunnable?.let { handler.removeCallbacks(it) }
        bindPeekCard(dir, overrideChannel = targetCh)

        b.transitionCard.visibility = View.VISIBLE
        b.transitionCard.alpha = 1f
        b.transitionProgress.visibility = View.VISIBLE
        if (!alreadyDragging) {
            b.videoContainer.translationY = 0f
            b.transitionCard.translationY = if (dir > 0) h else -h
        }

        b.videoContainer.animate().cancel()
        b.videoContainer.animate()
            .translationY(if (dir > 0) -h else h)
            .setDuration(220L)
            .setInterpolator(interp)
            .start()

        b.transitionCard.animate().cancel()
        b.transitionCard.animate()
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(interp)
            .withEndAction {
                // Opaque card now covers the screen: reset videoContainer silently behind it and start new stream.
                b.videoContainer.translationY = 0f
                if (commitHistory) {
                    if (randomMode) {
                        if (dir < 0) {
                            if (randomCursor > 0) randomCursor--
                        } else {
                            val replayingHistory = randomCursor >= 0 && randomCursor < randomTimeline.lastIndex
                            if (!replayingHistory) {
                                if (randomScopeAll) {
                                    allShuffleQueue.commit(allLiveCount, targetIdx, lastAllOffset)
                                    lastAllOffset = targetIdx
                                } else {
                                    shuffleQueue.commit(liveChannels.size, targetIdx, currentChannelIndex)
                                    currentChannelIndex = targetIdx
                                }
                            }
                            recordRandomForward(targetCh)
                        }
                    } else if (randomScopeAll) {
                        lastAllOffset = targetIdx
                    } else {
                        currentChannelIndex = targetIdx
                    }
                }
                val localIdx = liveChannels.indexOfFirst { it.streamId == targetCh.streamId }
                if (localIdx >= 0) currentChannelIndex = localIdx
                switchToChannel(targetCh, animate = false, direction = dir)
                prefetchAdjacentPeeks()

                val reveal = Runnable { finishChannelTransition() }
                transitionFallbackRunnable = reveal
                handler.postDelayed(reveal, 1100L)
            }
            .start()
    }

    private fun finishChannelTransition() {
        transitionFallbackRunnable?.let { handler.removeCallbacks(it) }
        transitionFallbackRunnable = null
        activePeekDir = 0
        b.videoContainer.animate().cancel()
        b.videoContainer.translationY = 0f
        if (!transitionActive && b.transitionCard.visibility != View.VISIBLE) return
        transitionActive = false
        b.transitionProgress.visibility = View.GONE
        b.transitionCard.animate().cancel()
        b.transitionCard.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                b.transitionCard.visibility = View.GONE
                b.transitionCard.translationY = 0f
                b.transitionCard.alpha = 1f
            }
            .start()
    }

    private fun playSibling(direction: Int) {
        if (kind == KIND_EPISODE) {
            if (direction > 0) {
                lifecycleScope.launch {
                    val next = db.episodeDao().nextEpisode(profileId, seriesId, season, episodeNumber)
                    if (next != null) {
                        playEpisode(
                            next.episodeId,
                            next.season,
                            next.episode,
                            next.title.ifBlank { "Episode ${next.episode}" },
                            url = next.url,
                            icon = next.icon,
                            forceOldFinished = false
                        )
                    } else ToastHelper.show(this@PlayerActivity, getString(R.string.error_no_content))
                }
            }
            return
        }
        if (kind != KIND_LIVE || transitionActive) return

        // Use pre-fetched peek when available so buttons, D-pad, and swipes share the same smooth motion.
        val readyPeek = if (direction > 0) nextPeek else prevPeek
        if (readyPeek != null && !inPipMode) {
            commitVerticalSwipe(direction, alreadyDragging = false, commitHistory = true)
            return
        }

        // Handle random history navigation (back and forward replay) uniformly for both scopes.
        if (randomMode) {
            seedRandomOrigin()
            if (direction < 0) {
                if (randomCursor <= 0) {
                    finishChannelTransition()
                    return
                }
                randomCursor--
                val back = randomTimeline[randomCursor]
                switchToChannel(back, animate = !inPipMode, direction = -1)
                prefetchAdjacentPeeks()
                return
            }
            if (randomCursor >= 0 && randomCursor < randomTimeline.lastIndex) {
                randomCursor++
                val fwd = randomTimeline[randomCursor]
                switchToChannel(fwd, animate = !inPipMode, direction = 1)
                prefetchAdjacentPeeks()
                return
            }
        }

        // Uniform random across ALL channels in the database (zero 1500-channel cap, zero category clustering).
        if (randomMode && randomScopeAll) {
            zapJob?.cancel()
            zapJob = lifecycleScope.launch {
                val (picked, total) = withContext(Dispatchers.IO) {
                    val epgOnly = prefs.hideLiveWithoutEpg
                    val blocked = blockedLiveArg()
                    val count = if (allLiveCount > 0) allLiveCount else dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profileId, epgOnly, blocked)
                    if (count <= 0) return@withContext null to 0
                    val offset = allShuffleQueue.next(count, lastAllOffset)
                    lastAllOffset = offset
                    dev.openstream.tv.ui.live.LiveEpgFilter.streamAtOffset(db, profileId, offset, epgOnly, blocked) to count
                }
                allLiveCount = total
                if (picked != null && picked.streamId != streamId) {
                    recordRandomForward(picked)
                    switchToChannel(picked, animate = !inPipMode, direction = 1)
                    prefetchAdjacentPeeks()
                } else {
                    finishChannelTransition()
                }
            }
            return
        }

        if (randomScopeAll && !randomMode) {
            zapJob?.cancel()
            zapJob = lifecycleScope.launch {
                val (picked, offset, total) = withContext(Dispatchers.IO) {
                    val epgOnly = prefs.hideLiveWithoutEpg
                    val blocked = blockedLiveArg()
                    val count = if (allLiveCount > 0) allLiveCount else dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profileId, epgOnly, blocked)
                    if (count <= 1) return@withContext Triple(null, lastAllOffset, count)
                    val cur = lastAllOffset.coerceIn(0, count - 1)
                    val nextOff = nextChannelIndex(cur, direction, count)
                    val ch = dev.openstream.tv.ui.live.LiveEpgFilter.streamAtOffset(db, profileId, nextOff, epgOnly, blocked)
                    Triple(ch, nextOff, count)
                }
                allLiveCount = total
                if (picked != null && picked.streamId != streamId) {
                    lastAllOffset = offset
                    switchToChannel(picked, animate = !inPipMode, direction = direction)
                    prefetchAdjacentPeeks()
                } else {
                    finishChannelTransition()
                }
            }
            return
        }

        if (liveChannels.isEmpty()) return
        val nextIdx = if (randomMode && liveChannels.size > 1) {
            shuffleQueue.next(liveChannels.size, currentChannelIndex)
        } else {
            nextChannelIndex(currentChannelIndex, direction, liveChannels.size)
        }
        if (nextIdx == currentChannelIndex) {
            finishChannelTransition()
            return
        }
        currentChannelIndex = nextIdx
        val target = liveChannels[nextIdx]
        if (randomMode) recordRandomForward(target)
        switchToChannel(target, animate = !inPipMode, direction = direction)
        prefetchAdjacentPeeks()
    }

    private fun toggleRandomMode() {
        peekJob?.cancel()
        zapJob?.cancel()
        randomMode = !randomMode
        shuffleQueue.reset()
        allShuffleQueue.reset()
        randomTimeline.clear()
        randomCursor = -1
        nextPeek = null
        prevPeek = null
        updateRandomIcon()
        if (randomMode) {
            seedRandomOrigin()
            val msg = if (randomScopeAll && allLiveCount > 0) {
                getString(R.string.player_random_on_all, allLiveCount)
            } else {
                getString(R.string.player_random_on_cat)
            }
            ToastHelper.show(this, msg)
            playSibling(1)
        } else {
            val localIdx = liveChannels.indexOfFirst { it.streamId == streamId }
            if (localIdx >= 0) currentChannelIndex = localIdx
            ToastHelper.show(this, getString(R.string.player_random_off))
            prefetchAdjacentPeeks()
        }
    }

    private fun updateRandomIcon() {
        b.btnRandom.setColorFilter(
            ContextCompat.getColor(
                this,
                if (randomMode) R.color.primaryLight else R.color.white
            )
        )
    }

    private fun chooseRandomScope() {
        lifecycleScope.launch {
            val total = withContext(Dispatchers.IO) {
                dev.openstream.tv.ui.live.LiveEpgFilter.count(db, profileId, prefs.hideLiveWithoutEpg, blockedLiveArg())
            }
            allLiveCount = total
            val options = listOf(
                getString(R.string.player_random_scope_cat),
                getString(R.string.player_random_scope_all_count, total)
            )
            val curAllOffset = if (total > 0) {
                currentLiveEntity()?.let { cur ->
                    withContext(Dispatchers.IO) {
                        dev.openstream.tv.ui.live.LiveEpgFilter.streamOffset(db, profileId, cur, prefs.hideLiveWithoutEpg, blockedLiveArg())
                            .coerceIn(0, total - 1)
                    }
                } ?: -1
            } else -1
            Dialogs.list(this@PlayerActivity, getString(R.string.player_random_scope_title), options, if (randomScopeAll) 1 else 0) { idx ->
                peekJob?.cancel()
                zapJob?.cancel()
                val wantAll = idx == 1
                randomScopeAll = wantAll
                shuffleQueue.reset()
                allShuffleQueue.reset()
                randomTimeline.clear()
                randomCursor = -1
                lastAllOffset = if (wantAll) curAllOffset else -1
                nextPeek = null
                prevPeek = null
                if (!randomMode) {
                    randomMode = true
                    updateRandomIcon()
                }
                seedRandomOrigin()
                playSibling(1)
            }
        }
    }

    private fun switchToChannel(ch: LiveStreamEntity, animate: Boolean = false, direction: Int = 1) {
        if (animate && !inPipMode) {
            if (direction > 0) {
                nextPeek = ch to if (randomScopeAll) lastAllOffset else currentChannelIndex
            } else {
                prevPeek = ch to if (randomScopeAll) lastAllOffset else currentChannelIndex
            }
            commitVerticalSwipe(direction, alreadyDragging = false, commitHistory = false)
            return
        }
        streamId = ch.streamId
        titleText = ch.name
        iconUrl = ch.icon
        epgChannelId = ch.epgChannelId
        categoryId = ch.categoryId
        directUrl = ch.url
        urlIsResolved = false
        b.title.text = ch.name
        channelAdapter?.updateSelected(ch.streamId)
        updateFavoriteIcon()
        loadNowNext()
        startPlayback(resumeOverride = 0L)
    }

    private fun updateEpisodeHeader() {
        val hasSeries = seriesNameText.isNotBlank()
        b.title.text = if (hasSeries) seriesNameText else titleText
        b.subtitle.text = formatEpisodeSubtitle(season, episodeNumber, titleText, hasSeries)
    }

    private fun playEpisode(
        episodeId: String,
        s: Int,
        e: Int,
        title: String,
        url: String = "",
        icon: String = "",
        forceOldFinished: Boolean = false
    ) {
        saveProgress(forceFinished = forceOldFinished || playbackEnded)
        playbackEnded = false
        engineStreamId = ""
        streamId = episodeId
        season = s
        episodeNumber = e
        titleText = title
        directUrl = url
        urlIsResolved = false
        if (icon.isNotBlank()) iconUrl = icon
        resumeMs = 0L
        lastKnownPosMs = 0L
        lastKnownDurMs = 0L
        updateEpisodeHeader()
        startPlayback(resumeOverride = 0L)
    }

    private fun loadNowNext() {
        epgJob?.cancel()
        if (!isLive || epgChannelId.isBlank()) {
            b.nowNext.text = getString(R.string.player_no_program)
            return
        }
        val expectedChannelId = epgChannelId
        epgJob = lifecycleScope.launch {
            val now = System.currentTimeMillis()
            val epg = db.epgDao()
            val current = epg.at(profileId, expectedChannelId, now)
            val next = epg.next(profileId, expectedChannelId, now)
            if (epgChannelId != expectedChannelId) return@launch
            val parts = ArrayList<String>()
            if (current != null) {
                parts.add(getString(R.string.now_playing) + ": " + current.title + " (" + Format.clock(current.startUtc) + " - " + Format.clock(current.endUtc) + ")")
            }
            if (next != null) parts.add(getString(R.string.next_program) + ": " + next.title)
            b.nowNext.text = if (parts.isEmpty()) getString(R.string.player_no_program) else parts.joinToString("   •   ")
        }
    }

    private fun showChannelPanel() {
        if (liveChannels.isEmpty()) {
            ToastHelper.show(this, getString(R.string.error_no_content))
            return
        }
        val adapter = channelAdapter ?: ChannelAdapter({ stream ->
            val idx = liveChannels.indexOfFirst { it.streamId == stream.streamId }
            if (idx >= 0) {
                currentChannelIndex = idx
                switchToChannel(stream)
            }
            b.channelPanel.visibility = View.GONE
            setControlsVisible(true)
        }).also { channelAdapter = it }

        adapter.selectedStreamId = streamId
        val rows = liveChannels.associate { ch -> ch.streamId to dev.openstream.tv.ui.adapters.NowNext() }
        adapter.submit(liveChannels, rows, false)
        lifecycleScope.launch {
            val favs = withContext(Dispatchers.IO) { db.favoriteDao().ids(profileId, "live").toSet() }
            adapter.updateMeta(rows, false, favs)
        }
        b.channelList.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        b.channelList.adapter = adapter
        b.channelPanel.visibility = View.VISIBLE
        b.channelList.post {
            b.channelList.scrollToPosition(currentChannelIndex)
            b.channelList.post {
                val target = b.channelList.findViewHolderForAdapterPosition(currentChannelIndex)?.itemView
                if (target != null) target.requestFocus()
                else if (!b.channelList.requestFocus()) b.btnCloseChannels.requestFocus()
            }
        }
        handler.removeCallbacks(hideRunnable)
    }

    private fun openEpg() {
        if (epgChannelId.isBlank()) {
            showInfo()
            return
        }
        startActivity(
            Intent(this, dev.openstream.tv.ui.epg.EpgActivity::class.java).apply {
                putExtra(dev.openstream.tv.ui.epg.EpgActivity.EXTRA_PROFILE_ID, profileId)
                putExtra(dev.openstream.tv.ui.epg.EpgActivity.EXTRA_CHANNEL_ID, epgChannelId)
                putExtra(dev.openstream.tv.ui.epg.EpgActivity.EXTRA_STREAM_ID, streamId)
            }
        )
    }

    // -----------------------------------------------------------------------
    // Tracks, speed, info, external
    // -----------------------------------------------------------------------

    private fun chooseTrack(audio: Boolean) {
        val e = engine ?: return
        val tracks = if (audio) e.audioTracks() else e.subtitleTracks()
        if (audio && tracks.isEmpty()) {
            ToastHelper.show(this, getString(R.string.player_audio_tracks) + ": " + getString(R.string.player_off))
            return
        }
        val labels = ArrayList<String>(tracks.size + 2)
        tracks.forEach { t ->
            val name = if (!audio && t.trackIndex <= 0 && t.label.equals("Off", ignoreCase = true)) {
                getString(R.string.player_off)
            } else t.label
            labels.add(if (t.selected) "✓ $name" else name)
        }
        val syncItemIdx = if (!audio) labels.size else -1
        if (!audio) {
            val delaySec = e.subtitleDelayMs() / 1000.0
            labels.add(getString(R.string.subtitle_sync_row, delaySec))
        }
        val styleItemIdx = if (!audio) labels.size else -1
        if (!audio) {
            labels.add(getString(R.string.subtitle_style_row))
        }
        val selected = tracks.indexOfFirst { it.selected }
        Dialogs.list(this, getString(if (audio) R.string.player_audio_tracks else R.string.player_subtitle_tracks), labels, selected) { idx ->
            when {
                idx in tracks.indices -> {
                    if (audio) e.selectAudio(tracks[idx]) else e.selectSubtitle(tracks[idx])
                    ToastHelper.show(this, tracks[idx].label)
                }
                idx == syncItemIdx -> chooseSubtitleDelay(e)
                idx == styleItemIdx -> chooseSubtitleStyle()
            }
        }
    }

    private fun chooseSubtitleDelay(e: PlayerEngine) {
        val cur = e.subtitleDelayMs()
        val steps = listOf(-2000L, -500L, -200L, 0L, 200L, 500L, 2000L)
        val labels = steps.map { delta ->
            if (delta == 0L) getString(R.string.subtitle_sync_reset)
            else String.format(java.util.Locale.US, "%+.1f s", delta / 1000.0)
        }
        Dialogs.list(
            this,
            getString(R.string.subtitle_sync_row, cur / 1000.0),
            labels,
            -1
        ) { idx ->
            val delta = steps[idx]
            val next = if (delta == 0L) 0L else (cur + delta).coerceIn(-60_000L, 60_000L)
            e.setSubtitleDelayMs(next)
            ToastHelper.show(this, getString(R.string.subtitle_sync_row, next / 1000.0))
        }
    }

    private fun chooseSubtitleStyle() {
        val options = listOf(
            getString(R.string.settings_subtitle_size) + " (${prefs.subtitleSizeSp} sp)",
            getString(R.string.settings_subtitle_color) + " (${prefs.subtitleColor})",
            getString(R.string.settings_subtitle_bg) + " (${prefs.subtitleBgMode})"
        )
        Dialogs.list(this, getString(R.string.subtitle_style_row), options, -1) { idx ->
            when (idx) {
                0 -> {
                    val sizes = listOf(12, 14, 16, 18, 20, 24, 28, 32)
                    Dialogs.list(this, getString(R.string.settings_subtitle_size), sizes.map { "$it sp" }, sizes.indexOf(prefs.subtitleSizeSp)) { i ->
                        prefs.subtitleSizeSp = sizes[i]
                        applySubtitleStyle()
                    }
                }
                1 -> {
                    val vals = listOf("white", "yellow")
                    val lbls = listOf(getString(R.string.subtitle_color_white), getString(R.string.subtitle_color_yellow))
                    Dialogs.list(this, getString(R.string.settings_subtitle_color), lbls, vals.indexOf(prefs.subtitleColor)) { i ->
                        prefs.subtitleColor = vals[i]
                        applySubtitleStyle()
                    }
                }
                2 -> {
                    val vals = listOf("translucent", "solid", "outline")
                    val lbls = listOf(
                        getString(R.string.subtitle_bg_translucent),
                        getString(R.string.subtitle_bg_solid),
                        getString(R.string.subtitle_bg_outline)
                    )
                    Dialogs.list(this, getString(R.string.settings_subtitle_bg), lbls, vals.indexOf(prefs.subtitleBgMode)) { i ->
                        prefs.subtitleBgMode = vals[i]
                        applySubtitleStyle()
                    }
                }
            }
        }
    }

    private fun chooseSpeed() {
        val options = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val labels = options.map { "%.2fx".format(it) }
        val selected = options.indexOfFirst { kotlin.math.abs(it - speed) < 0.01f }.coerceAtLeast(0)
        Dialogs.list(this, getString(R.string.player_speed), labels, selected) { idx ->
            speed = options[idx]
            engine?.setSpeed(speed)
            prefs.playbackSpeed = speed
            ToastHelper.show(this, labels[idx])
        }
    }

    private fun showInfo() {
        val e = engine
        val url = resolvedUrl.ifBlank { directUrl.ifBlank { "(derived)" } }
        val msg = buildString {
            appendLine("Title: $titleText")
            if (subtitleText.isNotBlank()) appendLine("Subtitle: $subtitleText")
            appendLine("Engine: ${e?.name ?: "-"}")
            appendLine("Type: $kind")
            appendLine("Stream: $streamId")
            appendLine("URL: ${url.take(120)}")
            appendLine("Buffer: ${prefs.bufferMs / 1000}s")
            appendLine("Aspect: ${aspectMode.key}")
            appendLine("Speed: ${"%.2f".format(speed)}x")
            val dur = e?.duration() ?: 0L
            if (dur > 0) appendLine("Duration: ${Format.duration(dur)}")
        }
        Dialogs.info(this, getString(R.string.player_info), msg)
    }

    private fun openExternal() {
        val url = resolvedUrl.ifBlank { directUrl }
        if (url.isBlank()) {
            ToastHelper.show(this, getString(R.string.player_external_missing))
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(url), "video/*")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.player_external)))
        } catch (e: Exception) {
            ToastHelper.show(this, getString(R.string.player_external_missing))
        }
    }

    private fun switchEngine() {
        val next = if (engine?.name == EngineSelector.MODE_MPV) {
            EngineSelector.MODE_EXO
        } else {
            EngineSelector.MODE_MPV
        }
        when (kind) {
            KIND_LIVE -> prefs.playerLive = next
            KIND_MOVIE -> prefs.playerMovies = next
            else -> prefs.playerSeries = next
        }
        b.errorPanel.visibility = View.GONE
        startPlayback(resumeOverride = safeResume(), forceRecreate = true)
    }

    // -----------------------------------------------------------------------
    // Favorites / progress / recent
    // -----------------------------------------------------------------------

    private fun favoriteKind(): String = when (kind) {
        KIND_LIVE -> "live"
        KIND_MOVIE -> "movie"
        else -> "series"
    }

    private fun favoriteId(): String = when (kind) {
        KIND_LIVE -> streamId
        KIND_MOVIE -> streamId
        else -> seriesId.ifBlank { streamId }
    }

    private fun updateFavoriteIcon() {
        lifecycleScope.launch {
            val fav = db.favoriteDao().isFavorite(profileId, favoriteKind(), favoriteId()) > 0
            b.btnFav.setImageResource(if (fav) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        }
    }

    private fun toggleFavorite() {
        lifecycleScope.launch {
            val kindName = favoriteKind()
            val id = favoriteId()
            if (db.favoriteDao().isFavorite(profileId, kindName, id) > 0) {
                db.favoriteDao().delete(profileId, kindName, id)
                ToastHelper.show(this@PlayerActivity, getString(R.string.removed_from_favorites))
            } else {
                db.favoriteDao().insert(
                    dev.openstream.tv.data.db.FavoriteEntity(
                        profileId = profileId,
                        kind = kindName,
                        streamId = id,
                        name = b.title.text.toString(),
                        icon = iconUrl,
                        categoryId = categoryId
                    )
                )
                ToastHelper.show(this@PlayerActivity, getString(R.string.added_to_favorites))
            }
            updateFavoriteIcon()
        }
    }

    private fun recordRecentLive() {
        if (kind != KIND_LIVE) return
        lifecycleScope.launch(Dispatchers.IO) {
            db.recentLiveDao().upsert(
                dev.openstream.tv.data.db.RecentLiveEntity(
                    profileId = profileId,
                    streamId = streamId,
                    name = b.title.text.toString(),
                    icon = iconUrl,
                    categoryId = categoryId,
                    watchedAt = System.currentTimeMillis()
                )
            )
        }
    }

    private fun saveProgress(forceFinished: Boolean = false) {
        if (kind == KIND_LIVE) return
        val forcedEnd = forceFinished || playbackEnded
        if (!forcedEnd && engineStreamId != streamId) return
        val e = engine
        val enginePos = e?.position() ?: 0L
        val engineDur = e?.duration() ?: 0L
        if (enginePos > 0L) lastKnownPosMs = enginePos
        if (engineDur > 0L) lastKnownDurMs = engineDur
        val pos = if (enginePos > 0L) enginePos else lastKnownPosMs
        val dur = if (engineDur > 0L) engineDur else lastKnownDurMs
        if (pos <= 1500L && !forcedEnd) return
        val finished = isPlaybackFinished(pos, dur, forcedEnd)
        val savedPos = if (finished && dur > 0L) dur else pos
        val entity = when (kind) {
            KIND_MOVIE -> ContinueWatchingEntity(
                profileId = profileId,
                kind = "movie",
                streamId = streamId,
                title = titleText,
                subtitle = "",
                poster = iconUrl,
                categoryId = categoryId,
                positionMs = savedPos,
                durationMs = dur,
                updatedAt = System.currentTimeMillis(),
                completed = finished
            )
            else -> ContinueWatchingEntity(
                profileId = profileId,
                kind = "episode",
                streamId = streamId,
                seriesId = seriesId,
                season = season,
                episode = episodeNumber,
                title = titleText,
                subtitle = seriesNameText.ifBlank { b.title.text.toString() },
                poster = iconUrl,
                categoryId = "",
                positionMs = savedPos,
                durationMs = dur,
                updatedAt = System.currentTimeMillis(),
                completed = finished
            )
        }
        val dao = db.continueDao()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
            runCatching { dao.upsert(entity) }
        }
    }

    // -----------------------------------------------------------------------
    // Keys, lifecycle
    // -----------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        // Unmute automatically when the user adjusts volume with the remote (+/-), then let Android apply the change.
        if (event.action == KeyEvent.ACTION_DOWN && muted &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            setMuted(false, showToast = true)
        }
        // Let the open channel drawer or error panel handle remote D-pad natively.
        if (b.channelPanel.visibility == View.VISIBLE || errorShown) {
            return super.dispatchKeyEvent(event)
        }
        val isCenter = keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (locked) {
            if (isCenter && event.action == KeyEvent.ACTION_DOWN) {
                val now = System.currentTimeMillis()
                if (now - lastUnlockPromptAt < 2000L) {
                    setLocked(false)
                } else {
                    lastUnlockPromptAt = now
                    ToastHelper.show(this, getString(R.string.player_locked))
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            return true
        }
        // Swallow the matching ACTION_UP after opening controls or triggering long-press mute.
        if (isCenter && event.action == KeyEvent.ACTION_UP) {
            handler.removeCallbacks(centerLongPressRunnable)
            if (centerLongPressFired || suppressNextCenterUp) {
                centerLongPressFired = false
                suppressNextCenterUp = false
                pendingShowControlsOnCenterUp = false
                return true
            }
            if (pendingShowControlsOnCenterUp) {
                pendingShowControlsOnCenterUp = false
                setControlsVisible(true)
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.repeatCount > 0) return !(controlsVisible && b.btnRandom.hasFocus())
                    centerLongPressFired = false
                    handler.removeCallbacks(centerLongPressRunnable)
                    if (!(controlsVisible && b.btnRandom.hasFocus())) {
                        handler.postDelayed(centerLongPressRunnable, CENTER_MUTE_HOLD_MS)
                    }
                    if (!controlsVisible) {
                        pendingShowControlsOnCenterUp = true
                        return true
                    }
                    if (b.seekBar.hasFocus() && pendingDpadSeekMs >= 0L) {
                        handler.removeCallbacks(dpadSeekRunnable)
                        dpadSeekRunnable.run()
                        suppressNextCenterUp = true
                        return true
                    }
                    scheduleHide()
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                    togglePlayPause()
                    setControlsVisible(true)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    engine?.play()
                    updatePlayIcon()
                    setControlsVisible(true)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    engine?.pause()
                    updatePlayIcon()
                    setControlsVisible(true)
                    return true
                }
                KeyEvent.KEYCODE_CAPTIONS -> {
                    setControlsVisible(true)
                    chooseTrack(audio = false)
                    return true
                }
                KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU -> {
                    if (keyCode == KeyEvent.KEYCODE_MENU && controlsVisible) {
                        setControlsVisible(false)
                    } else {
                        setControlsVisible(true)
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    val isMediaKey = keyCode == KeyEvent.KEYCODE_MEDIA_REWIND
                    if (!isLive && (isMediaKey || !controlsVisible || b.seekBar.hasFocus())) {
                        stepProgressiveSeek(direction = -1, repeatCount = event.repeatCount)
                        return true
                    }
                    if (controlsVisible) scheduleHide()
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    val isMediaKey = keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                    if (!isLive && (isMediaKey || !controlsVisible || b.seekBar.hasFocus())) {
                        stepProgressiveSeek(direction = 1, repeatCount = event.repeatCount)
                        return true
                    }
                    if (controlsVisible) scheduleHide()
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (!controlsVisible && isLive) {
                        playSibling(1)
                        return true
                    }
                    if (controlsVisible) scheduleHide()
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!controlsVisible && isLive) {
                        playSibling(-1)
                        return true
                    }
                    if (controlsVisible) scheduleHide()
                }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (isLive) { playSibling(1); return true }
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (isLive) { playSibling(-1); return true }
                }
            }
        } else if (event.action == KeyEvent.ACTION_UP) {
            if (seekKeyActive && (
                    keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                        keyCode == KeyEvent.KEYCODE_MEDIA_REWIND ||
                        keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                    )
            ) {
                commitProgressiveSeek()
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                keyCode == KeyEvent.KEYCODE_HEADSETHOOK ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                keyCode == KeyEvent.KEYCODE_MENU ||
                keyCode == KeyEvent.KEYCODE_INFO ||
                keyCode == KeyEvent.KEYCODE_CAPTIONS
            ) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (locked) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    val now = System.currentTimeMillis()
                    if (now - lastUnlockPromptAt < 2000L) {
                        setLocked(false)
                    } else {
                        lastUnlockPromptAt = now
                        ToastHelper.show(this, getString(R.string.player_locked))
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK -> false
                else -> true
            }
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (!controlsVisible) {
                    setControlsVisible(true)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (!controlsVisible && !isLive) {
                    engine?.let { it.seekTo((it.position() - 10_000L).coerceAtLeast(0)) }
                    showSeekHint()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!controlsVisible && !isLive) {
                    engine?.let { it.seekTo(it.position() + 10_000L) }
                    showSeekHint()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!controlsVisible && isLive) {
                    playSibling(1)
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!controlsVisible && isLive) {
                    playSibling(-1)
                    return true
                }
            }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (isLive) { playSibling(1); return true }
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (isLive) { playSibling(-1); return true }
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlayPause()
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                setControlsVisible(!controlsVisible)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun stepProgressiveSeek(direction: Int, repeatCount: Int) {
        val e = engine ?: return
        val dur = e.duration()
        if (seekOriginMs < 0L) seekOriginMs = e.position()
        val base = if (pendingDpadSeekMs >= 0L) pendingDpadSeekMs else seekOriginMs
        val target = SeekHelper.applyStep(base, dur, direction, repeatCount)
        seekKeyActive = true
        pendingDpadSeekMs = target
        lastUserSeekAtMs = System.currentTimeMillis()
        b.posText.text = Format.duration(target)
        if (dur > 0L) {
            b.seekBar.max = 1000
            b.seekBar.progress = ((target.toFloat() / dur.toFloat()) * 1000f).toInt().coerceIn(0, 1000)
        }
        showSeekPreview(target, seekOriginMs)
        handler.removeCallbacks(dpadSeekRunnable)
        handler.postDelayed(dpadSeekRunnable, 1200L)
        if (!controlsVisible) {
            b.bottomScrim.visibility = View.VISIBLE
            b.bottomBar.visibility = View.VISIBLE
            b.seekRow.visibility = View.VISIBLE
        }
        scheduleHide()
    }

    private fun showSeekPreview(targetMs: Long, originMs: Long) {
        handler.removeCallbacks(hideSeekHintRunnable)
        val delta = SeekHelper.formatDelta(targetMs - originMs)
        b.seekDeltaHint.text = "$delta  ·  ${Format.duration(targetMs)}"
        b.seekDeltaHint.visibility = View.VISIBLE
    }

    private fun commitProgressiveSeek() {
        handler.removeCallbacks(dpadSeekRunnable)
        seekKeyActive = false
        val target = pendingDpadSeekMs
        pendingDpadSeekMs = -1L
        seekOriginMs = -1L
        if (target >= 0L) {
            lastUserSeekAtMs = System.currentTimeMillis()
            lastKnownPosMs = target
            engine?.seekTo(target)
        }
        handler.removeCallbacks(hideSeekHintRunnable)
        handler.postDelayed(hideSeekHintRunnable, 800L)
        if (!controlsVisible) {
            handler.postDelayed({
                if (!controlsVisible && !seekKeyActive) {
                    b.bottomScrim.visibility = View.GONE
                    b.bottomBar.visibility = View.GONE
                }
            }, 900L)
        } else {
            scheduleHide()
        }
    }

    private fun showSeekHint() {
        val pos = engine?.position() ?: 0L
        b.posText.text = Format.duration(pos)
        if (!controlsVisible) {
            b.seekRow.visibility = View.VISIBLE
        }
    }

    // -----------------------------------------------------------------------
    // Picture-in-Picture (API 26+)
    // -----------------------------------------------------------------------

    private fun supportsPip(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun isTvDevice(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION

    private fun registerPipReceiverIfNeeded() {
        if (!supportsPip() || pipReceiverRegistered) return
        val filter = IntentFilter(ACTION_PIP_CONTROL)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(pipReceiver, filter)
        }
        pipReceiverRegistered = true
    }

    private fun buildPipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val (num, den) = PipHelper.clampedAspectRatio(videoAspect)
        val actions = ArrayList<RemoteAction>()
        val playing = engine?.isPlaying() == true
        val playPauseIntent = PendingIntent.getBroadcast(
            this,
            PIP_CMD_PLAY_PAUSE,
            Intent(ACTION_PIP_CONTROL).setPackage(packageName).putExtra(EXTRA_PIP_CMD, PIP_CMD_PLAY_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        actions.add(
            RemoteAction(
                Icon.createWithResource(this, if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                getString(if (playing) R.string.cd_pause else R.string.cd_play),
                getString(if (playing) R.string.cd_pause else R.string.cd_play),
                playPauseIntent
            )
        )
        if (isLive && liveChannels.size > 1) {
            val nextIntent = PendingIntent.getBroadcast(
                this,
                PIP_CMD_NEXT,
                Intent(ACTION_PIP_CONTROL).setPackage(packageName).putExtra(EXTRA_PIP_CMD, PIP_CMD_NEXT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            actions.add(
                RemoteAction(
                    Icon.createWithResource(this, if (randomMode) R.drawable.ic_shuffle else R.drawable.ic_skip_next),
                    getString(if (randomMode) R.string.player_random else R.string.player_next),
                    getString(if (randomMode) R.string.player_random else R.string.player_next),
                    nextIntent
                )
            )
        }
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational(num, den))
            .setActions(actions)
            .build()
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !supportsPip()) return
        runCatching { buildPipParams()?.let { setPictureInPictureParams(it) } }
    }

    private fun enterPipMode() {
        if (!supportsPip() || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            ToastHelper.show(this, getString(R.string.player_pip_unsupported))
            return
        }
        val params = buildPipParams() ?: return
        try {
            b.channelPanel.visibility = View.GONE
            setControlsVisible(false)
            enterPictureInPictureMode(params)
        } catch (_: Exception) {
            ToastHelper.show(this, getString(R.string.player_pip_unsupported))
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (supportsPip() && !isTvDevice() && !isFinishing && !locked && engine?.isPlaying() == true) {
            enterPipMode()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipMode = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            transitionActive = false
            activePeekDir = 0
            b.videoContainer.animate().cancel()
            b.videoContainer.translationY = 0f
            b.transitionCard.animate().cancel()
            b.transitionCard.visibility = View.GONE
            b.overlay.visibility = View.GONE
            b.channelPanel.visibility = View.GONE
            b.lockedOverlay.visibility = View.GONE
            b.loading.visibility = View.GONE
            b.mpvSubtitleView.visibility = View.GONE
            b.statusHud.visibility = View.GONE
            stopNetSpeedUpdates()
            handler.removeCallbacks(hideRunnable)
        } else {
            b.overlay.visibility = View.VISIBLE
            setControlsVisible(true)
            startNetSpeedUpdates()
        }
        applyAspect()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!isLive) {
            val pos = engine?.position()?.takeIf { it > 0L } ?: lastKnownPosMs
            if (pos > 0L) outState.putLong(STATE_RESUME_MS, pos)
            outState.putBoolean(STATE_PLAY_WHEN_READY, playWhenReady)
        }
    }

    override fun onPause() {
        super.onPause()
        saveProgress()
        val keepPlayingForPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode
        if (!keepPlayingForPip) {
            if (isFinishing) {
                // Stop & tear down mpv before Android destroys the SurfaceView to prevent native SIGABRT.
                playbackJob?.cancel()
                zapJob?.cancel()
                epgJob?.cancel()
                releaseEngine()
            } else {
                engine?.pause()
            }
        }
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(centerLongPressRunnable)
        centerLongPressFired = false
        pendingShowControlsOnCenterUp = false
        stopNetSpeedUpdates()
        unregisterVolumeObservers()
    }

    override fun onStop() {
        super.onStop()
        if (inPipMode || !isChangingConfigurations) {
            saveProgress()
            engine?.pause()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isLive && engine != null && playWhenReady) {
            // Resume playback after returning from background.
            engine?.play()
        }
        startNetSpeedUpdates()
        registerVolumeObservers()
        updateStatusHud()
        scheduleHide()
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideRunnable)
        handler.removeCallbacks(centerLongPressRunnable)
        transitionFallbackRunnable?.let { handler.removeCallbacks(it) }
        playbackJob?.cancel()
        stopNetSpeedUpdates()
        unregisterVolumeObservers()
        zapJob?.cancel()
        peekJob?.cancel()
        epgJob?.cancel()
        if (pipReceiverRegistered) {
            runCatching { unregisterReceiver(pipReceiver) }
            pipReceiverRegistered = false
        }
        saveProgress()
        releaseEngine()
        super.onDestroy()
    }
}

/** Pure helper for wrap-around live channel zapping. */
internal fun nextChannelIndex(current: Int, direction: Int, size: Int): Int {
    if (size <= 0) return 0
    if (size == 1) return 0
    return ((current + direction) % size + size) % size
}

/** Pure helper for formatting the player subtitle of a series episode. */
internal fun formatEpisodeSubtitle(season: Int, episode: Int, episodeTitle: String, hasSeries: Boolean): String {
    val code = if (season > 0) "S$season" + (if (episode > 0) "E$episode" else "") else ""
    return listOf(code, episodeTitle.takeIf { hasSeries }.orEmpty())
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

/** Pure helper deciding whether a movie or episode has been watched to completion. */
internal fun isPlaybackFinished(posMs: Long, durMs: Long, forceFinished: Boolean): Boolean {
    if (forceFinished) return true
    if (durMs <= 0L) return false
    return if (durMs >= 120_000L) {
        posMs >= durMs - 15_000L
    } else {
        posMs >= (durMs * 0.9f).toLong()
    }
}
