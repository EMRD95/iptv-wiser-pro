package dev.openstream.tv.ui.player

import android.content.Context
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

enum class AspectMode(val key: String) {
    AUTO("auto"), FIT("fit"), FILL("fill"), ZOOM("zoom"), R16_9("16:9"), R4_3("4:3");

    companion object {
        fun from(key: String): AspectMode = entries.firstOrNull { it.key == key } ?: AUTO
        val labels: List<String> = entries.map { it.key }
    }
}

data class TrackOption(
    val key: Int,
    val label: String,
    val selected: Boolean,
    val kind: String,
    val trackIndex: Int = -1,
    val vlcId: Int = -1,
    val codec: String = ""
)

interface PlayerEngine {
    interface Callback {
        fun onReady()
        fun onPlayingChanged(isPlaying: Boolean)
        fun onError(message: String)
        fun onEnded()
        fun onTracksChanged()
        fun onVideoSizeChanged(aspect: Float) {}
        fun onSubtitleTextChanged(text: String) {}
    }

    var callback: Callback?
    val name: String

    fun prepare(url: String, userAgent: String, headers: Map<String, String>, startMs: Long, isLive: Boolean, bufferMs: Int)
    fun play()
    fun pause()
    fun isPlaying(): Boolean
    fun seekTo(ms: Long)
    fun position(): Long
    fun duration(): Long
    fun setSpeed(speed: Float)
    fun setMuted(muted: Boolean) {}
    fun isMuted(): Boolean = false
    fun setAspect(mode: AspectMode)
    fun audioTracks(): List<TrackOption>
    fun subtitleTracks(): List<TrackOption>
    fun selectAudio(option: TrackOption)
    fun selectSubtitle(option: TrackOption)
    fun setSubtitleDelayMs(delayMs: Long) {}
    fun subtitleDelayMs(): Long = 0L
    fun currentAudioIndex(): Int
    fun currentSubtitleIndex(): Int
    fun videoAspect(): Float = 0f
    fun pendingSeekSafe(): Boolean = true
    fun release()
}

// ---------------------------------------------------------------------------
// Aspect ratio helper shared by both engines
// ---------------------------------------------------------------------------

object AspectHelper {
    /**
     * Computes target (width, height) in pixels for a video view inside `(containerWidth, containerHeight)`.
     * `videoAspect` is display width / height (including pixel aspect ratio), or `<= 0f` when unknown.
     */
    fun computeSize(
        mode: AspectMode,
        containerWidth: Int,
        containerHeight: Int,
        videoAspect: Float = 0f
    ): Pair<Int, Int> {
        if (containerWidth <= 0 || containerHeight <= 0) return containerWidth to containerHeight
        val validAspect = videoAspect.takeIf { it.isFinite() && it > 0.1f && it < 10f } ?: 0f
        return when (mode) {
            AspectMode.FILL -> containerWidth to containerHeight
            AspectMode.AUTO, AspectMode.FIT -> {
                if (validAspect <= 0f) containerWidth to containerHeight
                else fitInside(containerWidth, containerHeight, validAspect)
            }
            AspectMode.ZOOM -> {
                if (validAspect <= 0f) containerWidth to containerHeight
                else coverContainer(containerWidth, containerHeight, validAspect)
            }
            AspectMode.R16_9 -> fitInside(containerWidth, containerHeight, 16f / 9f)
            AspectMode.R4_3 -> fitInside(containerWidth, containerHeight, 4f / 3f)
        }
    }

    private fun fitInside(cw: Int, ch: Int, aspect: Float): Pair<Int, Int> {
        val containerAspect = cw.toFloat() / ch.toFloat()
        return if (aspect >= containerAspect) {
            cw to kotlin.math.round(cw / aspect).toInt().coerceAtLeast(1)
        } else {
            kotlin.math.round(ch * aspect).toInt().coerceAtLeast(1) to ch
        }
    }

    private fun coverContainer(cw: Int, ch: Int, aspect: Float): Pair<Int, Int> {
        val containerAspect = cw.toFloat() / ch.toFloat()
        return if (aspect >= containerAspect) {
            kotlin.math.round(ch * aspect).toInt().coerceAtLeast(1) to ch
        } else {
            cw to kotlin.math.round(cw / aspect).toInt().coerceAtLeast(1)
        }
    }

    fun apply(
        view: View,
        mode: AspectMode,
        containerWidth: Int,
        containerHeight: Int,
        videoAspect: Float = 0f,
        nativeFitHandlesAuto: Boolean = false
    ) {
        if (containerWidth <= 0 || containerHeight <= 0) return
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
        val targetW: Int
        val targetH: Int
        if (nativeFitHandlesAuto && mode != AspectMode.R16_9 && mode != AspectMode.R4_3) {
            targetW = ViewGroup.LayoutParams.MATCH_PARENT
            targetH = ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            val (w, h) = computeSize(mode, containerWidth, containerHeight, videoAspect)
            targetW = w
            targetH = h
        }
        if (lp.width != targetW || lp.height != targetH || lp.gravity != Gravity.CENTER) {
            lp.width = targetW
            lp.height = targetH
            lp.gravity = Gravity.CENTER
            view.layoutParams = lp
        }
    }
}

// ---------------------------------------------------------------------------
// Media3 / ExoPlayer engine
// ---------------------------------------------------------------------------

@OptIn(UnstableApi::class)
class ExoEngine(private val playerView: PlayerView, private val context: Context) : PlayerEngine {
    override var callback: PlayerEngine.Callback? = null
    override val name: String = "exo"

    private var player: ExoPlayer? = null
    private var audioGroups: List<Tracks.Group> = emptyList()
    private var subtitleGroups: List<Tracks.Group> = emptyList()
    private var muted: Boolean = false
    private var speed: Float = 1f
    private var startMs: Long = 0L
    private var currentVideoAspect: Float = 0f
    private var lastUserAgent: String = ""

    override fun prepare(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        startMs: Long,
        isLive: Boolean,
        bufferMs: Int
    ) {
        this.startMs = startMs.coerceAtLeast(0)
        currentVideoAspect = 0f
        val existing = player
        if (existing != null && lastUserAgent == userAgent) {
            audioGroups = emptyList()
            subtitleGroups = emptyList()
            val item = MediaItem.Builder().setUri(url).build()
            existing.setMediaItem(item, this.startMs)
            existing.setPlaybackSpeed(speed.coerceAtLeast(0.25f))
            existing.volume = if (muted) 0f else 1f
            existing.prepare()
            existing.playWhenReady = true
            return
        }
        releasePlayer()
        lastUserAgent = userAgent
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                bufferMs.coerceAtLeast(5_000),
                maxOf(bufferMs * 2, 30_000),
                minOf(bufferMs / 2, 2_500).coerceAtLeast(500),
                minOf(bufferMs / 2, 5_000).coerceAtLeast(1_000)
            )
            .build()
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(20_000)
            .setUserAgent(userAgent)
        val mediaSourceFactory = DefaultMediaSourceFactory(httpFactory)
        val p = ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
        player = p
        playerView.player = p
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> callback?.onReady()
                    Player.STATE_ENDED -> callback?.onEnded()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                callback?.onPlayingChanged(isPlaying)
            }

            override fun onPlayerError(error: PlaybackException) {
                val cause = error.cause
                val detail = buildString {
                    append(error.errorCodeName)
                    append(": ")
                    append(error.message ?: "")
                    if (cause != null) {
                        append(" (").append(cause.javaClass.simpleName)
                        if (cause.message != null) append(" - ").append(cause.message)
                        append(")")
                    }
                }
                android.util.Log.w("OpenStreamPlayer", "ExoPlayer error: $detail")
                callback?.onError(detail)
            }

            override fun onTracksChanged(tracks: Tracks) {
                rebuildGroups(p)
                callback?.onTracksChanged()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height
                    if (ratio.isFinite() && ratio > 0.1f) {
                        currentVideoAspect = ratio
                        callback?.onVideoSizeChanged(ratio)
                    }
                }
            }
        })
        val item = MediaItem.Builder().setUri(url).build()
        p.setMediaItem(item, this.startMs)
        p.setPlaybackSpeed(speed.coerceAtLeast(0.25f))
        p.volume = if (muted) 0f else 1f
        p.prepare()
        p.playWhenReady = true
    }

    private fun rebuildGroups(p: ExoPlayer) {
        val tracks = p.currentTracks
        audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        subtitleGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    }

    override fun play() {
        player?.play()
    }

    override fun pause() {
        player?.pause()
    }

    override fun isPlaying(): Boolean = player?.isPlaying == true

    override fun seekTo(ms: Long) {
        player?.seekTo(ms.coerceAtLeast(0))
    }

    override fun position(): Long = player?.currentPosition ?: 0L

    override fun duration(): Long {
        val d = player?.duration ?: 0L
        return if (d == C.TIME_UNSET) 0L else d
    }

    override fun setSpeed(speed: Float) {
        this.speed = speed
        player?.setPlaybackSpeed(speed)
    }

    override fun setMuted(muted: Boolean) {
        this.muted = muted
        player?.volume = if (muted) 0f else 1f
    }

    override fun isMuted(): Boolean = muted

    override fun setAspect(mode: AspectMode) {
        val resize = when (mode) {
            AspectMode.AUTO, AspectMode.FIT -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            AspectMode.FILL, AspectMode.R16_9, AspectMode.R4_3 -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
            AspectMode.ZOOM -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }
        playerView.resizeMode = resize
    }

    override fun videoAspect(): Float = currentVideoAspect

    override fun audioTracks(): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        audioGroups.forEachIndexed { gi, group ->
            for (ti in 0 until group.length) {
                val fmt = group.getTrackFormat(ti)
                val label = fmt.label ?: fmt.language ?: "Track ${out.size + 1}"
                out.add(
                    TrackOption(
                        key = gi,
                        label = label,
                        selected = group.isTrackSelected(ti),
                        kind = "audio",
                        trackIndex = ti
                    )
                )
            }
        }
        return out
    }

    override fun subtitleTracks(): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        val anySelected = subtitleGroups.any { g -> (0 until g.length).any { g.isTrackSelected(it) } }
        out.add(TrackOption(key = -1, label = "Off", selected = !anySelected, kind = "subtitle", trackIndex = -1))
        subtitleGroups.forEachIndexed { gi, group ->
            for (ti in 0 until group.length) {
                val fmt = group.getTrackFormat(ti)
                val label = fmt.label ?: fmt.language ?: "Subtitle ${out.size}"
                out.add(
                    TrackOption(
                        key = gi,
                        label = label,
                        selected = group.isTrackSelected(ti),
                        kind = "subtitle",
                        trackIndex = ti
                    )
                )
            }
        }
        return out
    }

    override fun selectAudio(option: TrackOption) {
        val p = player ?: return
        if (option.key < 0 || option.key >= audioGroups.size) return
        val group = audioGroups[option.key]
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex.coerceAtLeast(0)))
            .build()
    }

    override fun selectSubtitle(option: TrackOption) {
        val p = player ?: return
        if (option.key == -1) {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            return
        }
        if (option.key < 0 || option.key >= subtitleGroups.size) return
        val group = subtitleGroups[option.key]
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex.coerceAtLeast(0)))
            .build()
    }

    override fun currentAudioIndex(): Int = audioTracks().indexOfFirst { it.selected }

    override fun currentSubtitleIndex(): Int = subtitleTracks().indexOfFirst { it.selected }

    override fun release() {
        releasePlayer()
    }

    private fun releasePlayer() {
        player?.let {
            it.stop()
            it.release()
        }
        player = null
        playerView.player = null
        audioGroups = emptyList()
        subtitleGroups = emptyList()
    }
}

// ---------------------------------------------------------------------------
// Factory
// ---------------------------------------------------------------------------

object EngineFactory {
    /** Engines in the order the in-player "switch engine" button cycles through them. */
    val ENGINES: List<String> = listOf("mpv", "exo")

    fun create(
        engine: String,
        exoView: PlayerView,
        mpvView: android.view.SurfaceView
    ): PlayerEngine {
        // libmpv needs API 26 (its AAR's minSdk); older devices stay on ExoPlayer.
        val mpvAvailable = android.os.Build.VERSION.SDK_INT >= 26
        return if (engine == "mpv" && mpvAvailable) MpvEngine(mpvView, mpvView.context)
        else ExoEngine(exoView, exoView.context)
    }
}
