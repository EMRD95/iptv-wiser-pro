package dev.openstream.tv.ui.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import dev.openstream.mpv.MPVLib
import dev.openstream.tv.data.prefs.AppPrefs
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Option set for the mpv engine, kept pure so it can be unit-tested without the native library.
 *
 * The decode path is a three-step ladder (direct MediaCodec surface → GL + MediaCodec → software):
 * the first profile is the zero-copy hardware path, and an error on it falls back to the next one
 * instead of failing the stream.
 */
object MpvOptions {

    const val HWDEC_CODECS = "h264,vc1,hevc,vp8,vp9,av1,prores,mpeg2video,mpeg4"
    /** Raw HTTP responses (MPEG-TS live): reconnect through mid-stream EOFs. */
    const val STREAM_RECONNECT =
        "reconnect=1,reconnect_streamed=1,reconnect_delay_max=8,reconnect_on_http_error=5xx"

    /**
     * HLS manifests: EOF is the normal end of a playlist response, so `reconnect_streamed` would
     * reopen the tiny manifest forever while opening. Only retry HTTP errors.
     */
    const val STREAM_RECONNECT_HLS =
        "reconnect=1,reconnect_delay_max=8,reconnect_on_http_error=5xx"

    fun streamLavfOptions(url: String): String {
        val path = url.substringBefore('?').lowercase(Locale.ROOT)
        val hls = path.endsWith(".m3u8") || path.contains(".m3u8")
        return if (hls) STREAM_RECONNECT_HLS else STREAM_RECONNECT
    }
    private const val DEMUXER_MAX_LIVE = "16777216"       // 16 MiB (~5 s even at 25 Mbps 4K)
    private const val DEMUXER_MAX_LIVE_BACK = "4194304"   // 4 MiB back-buffer cap
    private const val DEMUXER_MAX_VOD = "100663296"       // 96 MiB

    data class Profile(val name: String, val vo: String, val hwdec: String)

    val PROFILES: List<Profile> = listOf(
        Profile("direct", "mediacodec_embed", "mediacodec"),
        Profile("gpu", "gpu", "mediacodec"),
        Profile("software", "gpu", "no")
    )

    data class Request(
        val url: String,
        val userAgent: String,
        val headers: Map<String, String>,
        val isLive: Boolean,
        val bufferMs: Int,
        val verifyTls: Boolean = false,
        val caFile: String? = null,
        val subtitleLang: String = "",
        val subtitleSizeSp: Int = 16,
        val isTv: Boolean = false,
        val audioLang: String = ""
    )

    private val BITMAP_SUB_CODECS = setOf(
        "hdmv_pgs_subtitle",
        "pgssub",
        "dvd_subtitle",
        "dvdsub",
        "dvb_subtitle",
        "dvbsub",
        "xsub",
        "vobsub",
        "dvb_teletext"
    )

    fun isBitmapSubtitleCodec(codec: String?): Boolean {
        if (codec.isNullOrBlank()) return false
        return BITMAP_SUB_CODECS.contains(codec.trim().lowercase(Locale.ROOT))
    }

    /**
     * `vo=mediacodec_embed` renders frames directly to Android's Surface and bypasses libass/OSD,
     * so text subtitles must be rendered via the Android TextView overlay from `sub-text`.
     * `vo=gpu` renders both styled ASS and bitmap subtitles natively via libass.
     */
    fun shouldUseOverlaySubtitles(profileIndex: Int): Boolean {
        val clamped = profileIndex.coerceIn(0, PROFILES.size - 1)
        return PROFILES[clamped].vo == "mediacodec_embed"
    }

    /** Automatically scales subtitles larger on Android TV for 10-foot living-room readability. */
    fun effectiveSubtitleSizeSp(baseSp: Int, isTv: Boolean): Float {
        val clamped = baseSp.coerceIn(8, 40).toFloat()
        return if (isTv) (clamped * 1.6f).coerceIn(20f, 56f) else clamped
    }

    fun subtitleFontSizeForMpv(sizeSp: Int, isTv: Boolean = false): Int =
        (effectiveSubtitleSizeSp(sizeSp, isTv) * 3f).toInt().coerceIn(24, 168)

    fun bufferSeconds(bufferMs: Int): Int = (bufferMs / 1000).coerceIn(1, 30)

    fun build(req: Request, profileIndex: Int): List<Pair<String, String>> {
        val profile = PROFILES[profileIndex.coerceIn(0, PROFILES.size - 1)]
        val out = ArrayList<Pair<String, String>>()
        fun set(k: String, v: String) {
            out.add(k to v)
        }
        set("vo", profile.vo)
        set("gpu-context", "android")
        set("hwdec", profile.hwdec)
        set("hwdec-codecs", HWDEC_CODECS)
        set("ao", "audiotrack")
        set("force-window", "no")
        set("idle", "yes")
        set("ytdl", "no")
        set("config", "no")
        set("terminal", "no")
        set("msg-level", "all=warn")
        set("osc", "no")
        set("osd-level", "0")
        set("keep-open", "no")
        set("save-position-on-quit", "no")
        set("sub-create-cc-track", "yes")
        set("sub-visibility", "yes")
        set("sub-auto", "fuzzy")
        set("sub-fonts-dir", "/system/fonts")
        set("sub-font-size", subtitleFontSizeForMpv(req.subtitleSizeSp, req.isTv).toString())
        val alang = req.audioLang.trim()
        if (alang.isNotEmpty()) set("alang", alang)
        val lang = req.subtitleLang.trim()
        if (lang.isNotEmpty()) {
            set("slang", lang)
            set("sid", "auto")
        } else {
            // Keep subtitles off unless the user explicitly configured a default language or picked a track.
            set("sid", "no")
        }
        set("volume-max", "150")
        set("flatten-editions", "yes")
        set("keepaspect", "yes")
        set("cache", "yes")
        val secs = bufferSeconds(req.bufferMs)
        if (req.isLive) {
            set("cache-secs", secs.coerceAtMost(5).toString())
            set("demuxer-readahead-secs", secs.coerceAtMost(3).toString())
            set("demuxer-max-bytes", DEMUXER_MAX_LIVE)
            set("demuxer-max-back-bytes", DEMUXER_MAX_LIVE_BACK)
            set("cache-pause-initial", "no")
            set("cache-pause-wait", "0.5")
            set("demuxer-lavf-probesize", "1048576")
            set("demuxer-lavf-analyzeduration", "2")
        } else {
            set("cache-secs", secs.coerceAtLeast(5).toString())
            set("demuxer-readahead-secs", secs.coerceAtLeast(2).toString())
            set("demuxer-max-bytes", DEMUXER_MAX_VOD)
        }
        set("network-timeout", "30")
        set("stream-lavf-o", streamLavfOptions(req.url))
        // libmpv's FFmpeg has no system CA store on Android; verification only makes sense with a
        // bundle. Off by default: IPTV panels routinely serve self-signed or expired certificates.
        if (req.verifyTls) {
            set("tls-verify", "yes")
            if (!req.caFile.isNullOrBlank()) set("tls-ca-file", req.caFile)
        } else {
            set("tls-verify", "no")
        }
        if (req.userAgent.isNotBlank()) set("user-agent", req.userAgent)
        if (req.headers.isNotEmpty()) {
            set("http-header-fields", req.headers.entries.joinToString(",") { "${it.key}: ${it.value}" })
        }
        return out
    }
}

/**
 * libmpv engine (FFmpeg demuxers + decoders) backed by the bundled [MPVLib] AAR.
 *
 * Covers what ExoPlayer cannot: MPEG-TS with exotic codecs, MPEG-PS, AC3/EAC3/DTS audio, catch-up
 * timeshift archives, and the many non-standard streams IPTV panels serve. The surface is a
 * [SurfaceView]; the engine creates one mpv core per [prepare], attaches the surface, then loads.
 */
class MpvEngine(private val surfaceView: SurfaceView, private val context: Context) : PlayerEngine {

    override var callback: PlayerEngine.Callback? = null
    override val name: String = "mpv"

    private val mainHandler = Handler(Looper.getMainLooper())

    private var mpv: MPVLib? = null
    private var observer: MpvObserver? = null
    private var request: MpvOptions.Request? = null
    private var profileIndex = 0
    private var surfaceReady = false
    private var loaded = false
    private var released = false
    private var liveReloads = 0
    private var coreGeneration = 0
    private var activeCoreOptionsKey: CoreOptionsKey? = null
    @Volatile private var isSwitching = false

    private data class CoreOptionsKey(
        val userAgent: String,
        val headers: Map<String, String>,
        val isLive: Boolean,
        val bufferMs: Int,
        val verifyTls: Boolean,
        val caFile: String?,
        val subtitleLang: String,
        val subtitleSizeSp: Int,
        val isTv: Boolean,
        val audioLang: String
    )

    companion object {
        private val shutdownExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "mpv-shutdown").apply { isDaemon = true }
        }

        internal data class SurfaceResumeSnapshot(
            val seekMs: Long,
            val audioTrackId: Int,
            val subtitleTrackId: Int,
            val wasPaused: Boolean
        )

        internal fun snapshotForSurfaceDestroy(
            loaded: Boolean,
            isLive: Boolean,
            livePosMs: Long,
            cachedPosMs: Long,
            existingPendingSeekMs: Long,
            audioTrackId: Int,
            existingPendingAudioId: Int,
            subtitleTrackId: Int,
            existingPendingSubId: Int,
            paused: Boolean
        ): SurfaceResumeSnapshot? {
            if (!loaded || isLive) return null
            val pos = when {
                livePosMs > 1500L -> livePosMs
                cachedPosMs > 1500L -> cachedPosMs
                existingPendingSeekMs > 1500L -> existingPendingSeekMs
                else -> -1L
            }
            return SurfaceResumeSnapshot(
                seekMs = pos,
                audioTrackId = if (audioTrackId > 0) audioTrackId else existingPendingAudioId,
                subtitleTrackId = if (subtitleTrackId > 0) subtitleTrackId else existingPendingSubId,
                wasPaused = paused
            )
        }

        fun canReuseCore(prev: MpvOptions.Request?, next: MpvOptions.Request): Boolean {
            if (prev == null) return false
            return prev.userAgent == next.userAgent &&
                prev.headers == next.headers &&
                prev.isLive == next.isLive &&
                prev.bufferMs == next.bufferMs &&
                prev.verifyTls == next.verifyTls &&
                prev.caFile == next.caFile &&
                prev.subtitleLang == next.subtitleLang &&
                prev.subtitleSizeSp == next.subtitleSizeSp &&
                prev.isTv == next.isTv &&
                prev.audioLang == next.audioLang
        }
    }

    @Volatile private var timePosMs: Long = 0
    @Volatile private var durationMs: Long = 0
    @Volatile private var paused: Boolean = false
    @Volatile private var ended: Boolean = false
    @Volatile private var muted: Boolean = false
    private var speed: Float = 1f
    private var aspect: AspectMode = AspectMode.AUTO
    private var pendingSeekMs: Long = -1
    private var pendingAudioTrackId: Int = -1
    private var pendingSubtitleTrackId: Int = -1
    private var pendingExternalSubtitles: List<ExternalSubtitle> = emptyList()

    override fun setExternalSubtitles(subtitles: List<ExternalSubtitle>) {
        pendingExternalSubtitles = subtitles
    }
    @Volatile private var restorePausedOnLoad: Boolean = false
    @Volatile private var subDelayMs: Long = 0L
    @Volatile private var lastSubText: String = ""
    @Volatile private var currentVideoAspect: Float = 0f
    @Volatile private var videoParamAspect: Double = 0.0
    @Volatile private var videoW: Long = 0
    @Volatile private var videoH: Long = 0
    @Volatile private var videoPar: Double = 1.0
    @Volatile private var dWidth: Long = 0
    @Volatile private var dHeight: Long = 0

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            surfaceReady = true
            val m = mpv
            if (m != null) {
                runCatching { m.attachSurface(holder.surface) }
                if (!loaded) loadFile()
            }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            surfaceReady = false
            // Never call detachSurface() (wid=0) on a running mediacodec_embed VO: mpv asserts and SIGABRTs.
            // Stop playback cleanly so the VO releases the window before Android destroys the Surface,
            // while caching VOD position, tracks, and pause state for seamless reload on return.
            if (!released) {
                val m = mpv
                if (m != null) {
                    val livePos = if (loaded && !isSwitching) {
                        runCatching { m.getPropertyDouble("time-pos") }.getOrNull()
                            ?.takeIf { !it.isNaN() && it > 0.0 }
                            ?.let { (it * 1000.0).toLong() } ?: 0L
                    } else {
                        0L
                    }
                    val snap = snapshotForSurfaceDestroy(
                        loaded = loaded,
                        isLive = request?.isLive == true,
                        livePosMs = livePos,
                        cachedPosMs = timePosMs,
                        existingPendingSeekMs = pendingSeekMs,
                        audioTrackId = if (loaded) currentAudioTrackId() else 0,
                        existingPendingAudioId = pendingAudioTrackId,
                        subtitleTrackId = if (loaded) currentSubtitleTrackId() else 0,
                        existingPendingSubId = pendingSubtitleTrackId,
                        paused = paused
                    )
                    if (snap != null) {
                        if (snap.seekMs > 1500L) {
                            pendingSeekMs = snap.seekMs
                            timePosMs = snap.seekMs
                        }
                        pendingAudioTrackId = snap.audioTrackId
                        pendingSubtitleTrackId = snap.subtitleTrackId
                        restorePausedOnLoad = snap.wasPaused
                    }
                    loaded = false
                    isSwitching = false
                    runCatching { m.setPropertyBoolean("pause", true) }
                    runCatching { m.command(arrayOf("stop")) }
                } else {
                    loaded = false
                    isSwitching = false
                }
            }
        }
    }

    init {
        surfaceView.holder.addCallback(surfaceCallback)
        surfaceReady = surfaceView.holder.surface?.isValid == true
    }

    // -- PlayerEngine ---------------------------------------------------------

    override fun prepare(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        startMs: Long,
        isLive: Boolean,
        bufferMs: Int,
        drmType: String,
        drmKey: String,
        manifestType: String
    ) {
        mainHandler.removeCallbacksAndMessages(null)
        val prevRequest = request
        released = false
        liveReloads = 0
        ended = false
        paused = false
        timePosMs = 0
        durationMs = 0
        currentVideoAspect = 0f
        videoParamAspect = 0.0
        videoW = 0
        videoH = 0
        videoPar = 1.0
        dWidth = 0
        dHeight = 0
        pendingSeekMs = if (startMs > 0) startMs else -1
        pendingAudioTrackId = -1
        pendingSubtitleTrackId = -1
        restorePausedOnLoad = false
        subDelayMs = 0L
        emitSubtitleText("")
        val appPrefs = AppPrefs(context)
        val verify = appPrefs.tlsVerify
        val caFile = if (verify) MpvCertificates.bundle(context)?.absolutePath else null
        val isTv = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        val nextRequest = MpvOptions.Request(
            url = url,
            userAgent = userAgent,
            headers = headers,
            isLive = isLive,
            bufferMs = bufferMs,
            verifyTls = verify,
            caFile = caFile,
            subtitleLang = appPrefs.subtitleLanguage,
            subtitleSizeSp = appPrefs.subtitleSizeSp,
            isTv = isTv,
            audioLang = dev.openstream.tv.util.Languages.preferredAudioLanguages(context).joinToString(",")
        )
        request = nextRequest

        // Reuse the live libmpv core on zapping (loadfile replace) to avoid Surface/MediaCodec teardown races.
        val existing = mpv
        if (existing != null && surfaceReady && canReuseCore(prevRequest, nextRequest) && activeCoreOptionsKey != null) {
            isSwitching = true
            runCatching { existing.setPropertyString("stream-lavf-o", MpvOptions.streamLavfOptions(nextRequest.url)) }
            runCatching { existing.setPropertyDouble("sub-delay", 0.0) }
            runCatching { existing.setPropertyString("aid", "auto") }
            runCatching { existing.setPropertyString("sid", if (nextRequest.subtitleLang.isBlank()) "no" else "auto") }
            runCatching { existing.setPropertyBoolean("pause", false) }
            runCatching { existing.setPropertyDouble("speed", speed.coerceAtLeast(0.25f).toDouble()) }
            applyAspect()
            loadFile(forceReplace = true)
            return
        }

        profileIndex = 0
        loaded = false
        isSwitching = false
        startCore()
    }

    override fun play() {
        paused = false
        restorePausedOnLoad = false
        mpv?.let { m ->
            runCatching { m.setPropertyBoolean("pause", false) }
            if (!loaded && surfaceReady && request != null) loadFile()
        }
    }

    override fun pause() {
        paused = true
        restorePausedOnLoad = true
        mpv?.let { m -> runCatching { m.setPropertyBoolean("pause", true) } }
    }

    override fun isPlaying(): Boolean = loaded && !paused && !ended

    override fun seekTo(ms: Long) {
        val target = ms.coerceAtLeast(0)
        val m = mpv
        if (m == null || !loaded) {
            pendingSeekMs = target
            return
        }
        timePosMs = target
        val secs = String.format(Locale.US, "%.3f", target / 1000.0)
        runCatching { m.command(arrayOf("seek", secs, "absolute")) }
    }

    override fun position(): Long {
        if (!loaded && pendingSeekMs > 0L) return pendingSeekMs
        if (loaded && !isSwitching) {
            mpv?.let { m ->
                val d = runCatching { m.getPropertyDouble("time-pos") }.getOrNull()
                if (d != null && !d.isNaN() && d >= 0.0) timePosMs = (d * 1000).toLong()
            }
        }
        return timePosMs
    }

    override fun duration(): Long {
        mpv?.let { m ->
            val d = runCatching { m.getPropertyDouble("duration") }.getOrNull()
            if (d != null && !d.isNaN() && d > 0) durationMs = (d * 1000).toLong()
        }
        return durationMs
    }

    override fun setSpeed(speed: Float) {
        this.speed = speed
        mpv?.let { runCatching { it.setPropertyDouble("speed", speed.coerceAtLeast(0.25f).toDouble()) } }
    }

    override fun setMuted(muted: Boolean) {
        this.muted = muted
        mpv?.let { runCatching { it.setPropertyBoolean("mute", muted) } }
    }

    override fun isMuted(): Boolean = muted

    override fun setAspect(mode: AspectMode) {
        aspect = mode
        applyAspect()
    }

    override fun videoAspect(): Float = currentVideoAspect

    private fun applyAspect() {
        val m = mpv ?: return
        runCatching {
            when (aspect) {
                AspectMode.AUTO, AspectMode.FIT, AspectMode.ZOOM -> {
                    // SurfaceView bounds are fitted/covered by AspectHelper so mediacodec_embed keeps exact ratio.
                    m.setPropertyString("keepaspect", "yes")
                    m.setPropertyString("video-aspect-override", "no")
                    m.setPropertyDouble("panscan", 0.0)
                }
                AspectMode.FILL -> {
                    m.setPropertyString("keepaspect", "no")
                    m.setPropertyString("video-aspect-override", "no")
                    m.setPropertyDouble("panscan", 0.0)
                }
                AspectMode.R16_9 -> {
                    m.setPropertyString("keepaspect", "no")
                    m.setPropertyString("video-aspect-override", "16:9")
                    m.setPropertyDouble("panscan", 0.0)
                }
                AspectMode.R4_3 -> {
                    m.setPropertyString("keepaspect", "no")
                    m.setPropertyString("video-aspect-override", "4:3")
                    m.setPropertyDouble("panscan", 0.0)
                }
            }
        }
    }

    private fun updateVideoAspect(notifyAlways: Boolean = false) {
        val m = mpv
        if (notifyAlways && m != null) {
            runCatching { m.getPropertyDouble("video-params/aspect") }.getOrNull()?.let { if (!it.isNaN() && it > 0.0) videoParamAspect = it }
            runCatching { m.getPropertyInt("dwidth") }.getOrNull()?.let { if (it > 0) dWidth = it.toLong() }
            runCatching { m.getPropertyInt("dheight") }.getOrNull()?.let { if (it > 0) dHeight = it.toLong() }
            runCatching { m.getPropertyInt("video-params/w") }.getOrNull()?.let { if (it > 0) videoW = it.toLong() }
            runCatching { m.getPropertyInt("video-params/h") }.getOrNull()?.let { if (it > 0) videoH = it.toLong() }
            runCatching { m.getPropertyDouble("video-params/par") }.getOrNull()?.let { if (!it.isNaN() && it > 0.0) videoPar = it }
        }
        val computed = when {
            videoParamAspect > 0.1 && videoParamAspect < 10.0 -> videoParamAspect.toFloat()
            dWidth > 0 && dHeight > 0 -> dWidth.toFloat() / dHeight.toFloat()
            videoW > 0 && videoH > 0 -> ((videoW * videoPar) / videoH).toFloat()
            else -> 0f
        }
        if (computed > 0.1f && computed < 10f && (notifyAlways || kotlin.math.abs(computed - currentVideoAspect) > 0.005f)) {
            currentVideoAspect = computed
            callback?.onVideoSizeChanged(computed)
        }
    }

    override fun audioTracks(): List<TrackOption> = tracksOf("audio")

    override fun subtitleTracks(): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        val selectedId = currentSubtitleTrackId()
        out.add(TrackOption(key = -1, label = "Off", selected = selectedId <= 0, kind = "subtitle", trackIndex = -1))
        tracksOf("sub").forEach { out.add(it) }
        return out
    }

    private fun tracksOf(type: String): List<TrackOption> {
        val m = mpv ?: return emptyList()
        val count = runCatching { m.getPropertyInt("track-list/count") }.getOrNull() ?: return emptyList()
        val out = ArrayList<TrackOption>()
        for (i in 0 until count) {
            val t = runCatching { m.getPropertyString("track-list/$i/type") }.getOrNull()
            if (t != type) continue
            val id = runCatching { m.getPropertyInt("track-list/$i/id") }.getOrNull() ?: continue
            val title = runCatching { m.getPropertyString("track-list/$i/title") }.getOrNull()
            val lang = runCatching { m.getPropertyString("track-list/$i/lang") }.getOrNull()
            val codec = runCatching { m.getPropertyString("track-list/$i/codec") }.getOrNull()
            val selected = runCatching { m.getPropertyBoolean("track-list/$i/selected") }.getOrNull() == true
            val label = title?.takeIf { it.isNotBlank() }
                ?: lang?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT)
                ?: codec?.takeIf { it.isNotBlank() }
                ?: "Track $i"
            out.add(
                TrackOption(
                    key = out.size,
                    label = label,
                    selected = selected,
                    kind = if (type == "sub") "subtitle" else "audio",
                    trackIndex = id,
                    codec = codec ?: ""
                )
            )
        }
        return out
    }

    private fun currentAudioTrackId(): Int =
        runCatching { mpv?.getPropertyInt("aid") }.getOrNull() ?: 0

    private fun currentSubtitleTrackId(): Int =
        runCatching { mpv?.getPropertyInt("sid") }.getOrNull() ?: 0

    override fun selectAudio(option: TrackOption) {
        val value = if (option.trackIndex <= 0) "no" else option.trackIndex.toString()
        mpv?.let { runCatching { it.setPropertyString("aid", value) } }
    }

    private fun emitSubtitleText(raw: String) {
        val cleaned = if (MpvOptions.shouldUseOverlaySubtitles(profileIndex)) raw.trim() else ""
        if (cleaned == lastSubText) return
        lastSubText = cleaned
        callback?.onSubtitleTextChanged(cleaned)
    }

    override fun selectSubtitle(option: TrackOption) {
        if (option.trackIndex <= 0) {
            pendingSubtitleTrackId = -1
            mpv?.let { runCatching { it.setPropertyString("sid", "no") } }
            emitSubtitleText("")
            return
        }
        val isBitmap = MpvOptions.isBitmapSubtitleCodec(option.codec)
        if (isBitmap && MpvOptions.shouldUseOverlaySubtitles(profileIndex) && profileIndex < MpvOptions.PROFILES.size - 1) {
            // Bitmap subtitles (PGS/DVB/DVD) cannot be forwarded as sub-text; upgrade VO to gpu/libass.
            pendingSeekMs = position()
            pendingAudioTrackId = currentAudioTrackId().takeIf { it > 0 } ?: -1
            pendingSubtitleTrackId = option.trackIndex
            emitSubtitleText("")
            profileIndex = 1
            loaded = false
            isSwitching = false
            startCore()
            return
        }
        pendingSubtitleTrackId = option.trackIndex
        mpv?.let { m ->
            runCatching { m.setPropertyString("sub-visibility", "yes") }
            runCatching { m.setPropertyString("sid", option.trackIndex.toString()) }
            runCatching { m.setPropertyDouble("sub-delay", subDelayMs / 1000.0) }
            if (MpvOptions.shouldUseOverlaySubtitles(profileIndex)) {
                val now = runCatching { m.getPropertyString("sub-text") }.getOrNull().orEmpty()
                emitSubtitleText(now)
            } else {
                emitSubtitleText("")
            }
        }
    }

    override fun setSubtitleDelayMs(delayMs: Long) {
        subDelayMs = delayMs.coerceIn(-60_000L, 60_000L)
        mpv?.let { runCatching { it.setPropertyDouble("sub-delay", subDelayMs / 1000.0) } }
    }

    override fun subtitleDelayMs(): Long = subDelayMs

    override fun currentAudioIndex(): Int = audioTracks().indexOfFirst { it.selected }

    override fun currentSubtitleIndex(): Int {
        val list = subtitleTracks()
        val idx = list.indexOfFirst { it.selected && it.trackIndex > 0 }
        return if (idx < 0) 0 else idx
    }

    override fun release() {
        released = true
        coreGeneration++
        isSwitching = false
        emitSubtitleText("")
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { surfaceView.holder.removeCallback(surfaceCallback) }
        destroyCore()
        request = null
    }

    // -- core lifecycle -------------------------------------------------------

    private fun startCore() {
        val gen = ++coreGeneration
        destroyCore()
        if (released) return
        val req = request ?: return
        val lib = try {
            MPVLib.create(context)
        } catch (e: Throwable) {
            callback?.onError("mpv: native library unavailable (${e.javaClass.simpleName})")
            return
        } ?: run {
            callback?.onError("mpv: could not create the player core")
            return
        }
        val obs = MpvObserver(gen)
        observer = obs
        try {
            for ((k, v) in MpvOptions.build(req, profileIndex)) lib.setOptionString(k, v)
            lib.init()
            lib.addObserver(obs)
            observeProperties(lib)
            lib.setPropertyDouble("speed", speed.coerceAtLeast(0.25f).toDouble())
            if (muted) lib.setPropertyBoolean("mute", true)
            if (paused) lib.setPropertyBoolean("pause", true)
        } catch (e: Throwable) {
            runCatching { lib.destroy() }
            callback?.onError("mpv: init failed (${e.message ?: e.javaClass.simpleName})")
            return
        }
        mpv = lib
        activeCoreOptionsKey = CoreOptionsKey(
            req.userAgent,
            req.headers,
            req.isLive,
            req.bufferMs,
            req.verifyTls,
            req.caFile,
            req.subtitleLang,
            req.subtitleSizeSp,
            req.isTv,
            req.audioLang
        )
        applyAspect()
        if (surfaceReady) {
            val ok = runCatching { lib.attachSurface(surfaceView.holder.surface) }.getOrDefault(false)
            if (ok) loadFile(forceReplace = false)
            // No surface yet: surfaceCreated will attach and flush the load.
        }
    }

    private fun observeProperties(lib: MPVLib) {
        runCatching { lib.observeProperty("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE) }
        runCatching { lib.observeProperty("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE) }
        runCatching { lib.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG) }
        runCatching { lib.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG) }
        runCatching { lib.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG) }
        runCatching { lib.observeProperty("video-params/aspect", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE) }
        runCatching { lib.observeProperty("video-params/par", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE) }
        runCatching { lib.observeProperty("video-params/w", MPVLib.MpvFormat.MPV_FORMAT_INT64) }
        runCatching { lib.observeProperty("video-params/h", MPVLib.MpvFormat.MPV_FORMAT_INT64) }
        runCatching { lib.observeProperty("dwidth", MPVLib.MpvFormat.MPV_FORMAT_INT64) }
        runCatching { lib.observeProperty("dheight", MPVLib.MpvFormat.MPV_FORMAT_INT64) }
        runCatching { lib.observeProperty("sub-text", MPVLib.MpvFormat.MPV_FORMAT_STRING) }
        runCatching { lib.observeProperty("sid", MPVLib.MpvFormat.MPV_FORMAT_INT64) }
    }

    private fun loadFile(forceReplace: Boolean = false) {
        val m = mpv ?: return
        val req = request ?: return
        if (loaded && !forceReplace) return
        try {
            m.command(arrayOf("loadfile", req.url, "replace"))
            loaded = true
        } catch (e: Throwable) {
            isSwitching = false
            callback?.onError("mpv: load failed (${e.message ?: e.javaClass.simpleName})")
        }
    }

    private fun destroyCore() {
        val m = mpv ?: return
        mpv = null
        activeCoreOptionsKey = null
        observer?.let { runCatching { m.removeObserver(it) } }
        observer = null
        loaded = false
        // Never set wid=0 (detachSurface) before destroy on mediacodec_embed (causes native SIGABRT).
        // requestShutdown() + destroy() on a dedicated worker thread avoids UI ANRs on stalled sockets
        // and nativeDestroy() safely releases the Surface global ref after mpv_terminate_destroy().
        runCatching { m.requestShutdown() }
        shutdownExecutor.execute {
            runCatching { m.destroy() }
        }
    }

    private fun retryWithNextProfile(gen: Int) {
        mainHandler.post {
            if (released || gen != coreGeneration || isSwitching) return@post
            if (profileIndex >= MpvOptions.PROFILES.size - 1) {
                callback?.onError("mpv playback error")
                return@post
            }
            profileIndex++
            loaded = false
            startCore()
        }
    }

    private fun reloadLive(gen: Int) {
        mainHandler.post {
            if (released || gen != coreGeneration || isSwitching) return@post
            if (liveReloads >= 3) {
                callback?.onEnded()
                return@post
            }
            liveReloads++
            mainHandler.postDelayed({
                if (released || gen != coreGeneration || isSwitching) return@postDelayed
                val m = mpv
                val req = request
                if (m != null && req != null && surfaceReady) {
                    isSwitching = true
                    loadFile(forceReplace = true)
                } else {
                    startCore()
                }
            }, 1200)
        }
    }

    private inner class MpvObserver(private val gen: Int) : MPVLib.EventObserver {
        override fun eventProperty(property: String) = Unit

        override fun eventProperty(property: String, value: Long) {
            if (released || gen != coreGeneration) return
            when (property) {
                "video-params/w" -> if (value > 0) { videoW = value; updateVideoAspect() }
                "video-params/h" -> if (value > 0) { videoH = value; updateVideoAspect() }
                "dwidth" -> if (value > 0) { dWidth = value; updateVideoAspect() }
                "dheight" -> if (value > 0) { dHeight = value; updateVideoAspect() }
                "sid" -> if (value <= 0) emitSubtitleText("")
            }
        }

        override fun eventProperty(property: String, value: Double) {
            if (released || gen != coreGeneration) return
            when (property) {
                "time-pos" -> if (loaded && !isSwitching && !value.isNaN() && value >= 0.0) {
                    timePosMs = (value * 1000).toLong()
                }
                "duration" -> if (!value.isNaN() && value > 0) durationMs = (value * 1000).toLong()
                "video-params/aspect" -> if (!value.isNaN() && value > 0.0) { videoParamAspect = value; updateVideoAspect() }
                "video-params/par" -> if (!value.isNaN() && value > 0.0) { videoPar = value; updateVideoAspect() }
            }
        }

        override fun eventProperty(property: String, value: Boolean) {
            if (released || gen != coreGeneration) return
            when (property) {
                "pause" -> {
                    paused = value
                    callback?.onPlayingChanged(!value && loaded)
                }
                "eof-reached" -> if (value && !isSwitching) ended = true
            }
        }

        override fun eventProperty(property: String, value: String) {
            if (released || gen != coreGeneration) return
            if (property == "sub-text") emitSubtitleText(value)
        }

        override fun event(eventId: Int) {
            if (released || gen != coreGeneration) return
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_START_FILE -> {
                    val activePath = runCatching { mpv?.getPropertyString("path") }.getOrNull()
                    val expectedUrl = request?.url
                    if (activePath.isNullOrBlank() || activePath == expectedUrl) {
                        isSwitching = false
                    }
                }
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                    loaded = true
                    isSwitching = false
                    ended = false
                    val shouldPause = restorePausedOnLoad
                    restorePausedOnLoad = false
                    paused = shouldPause
                    applyAspect()
                    mpv?.let { m ->
                        runCatching { m.setPropertyDouble("speed", speed.coerceAtLeast(0.25f).toDouble()) }
                        runCatching { m.setPropertyBoolean("mute", muted) }
                        runCatching { m.setPropertyBoolean("pause", shouldPause) }
                    }
                    val seek = pendingSeekMs
                    pendingSeekMs = -1
                    if (seek > 1500) {
                        timePosMs = seek
                        mpv?.let { runCatching { it.command(arrayOf("seek", String.format(Locale.US, "%.3f", seek / 1000.0), "absolute", "exact")) } }
                    }
                    val restoreAid = pendingAudioTrackId
                    pendingAudioTrackId = -1
                    if (restoreAid > 0) {
                        mpv?.let { runCatching { it.setPropertyString("aid", restoreAid.toString()) } }
                    }
                    val restoreSid = pendingSubtitleTrackId
                    pendingSubtitleTrackId = -1
                    if (pendingExternalSubtitles.isNotEmpty()) {
                        val subsToAdd = pendingExternalSubtitles
                        mpv?.let { m ->
                            for (sub in subsToAdd) {
                                runCatching {
                                    m.command(arrayOf("sub-add", sub.url, "auto", sub.label.ifBlank { sub.language }, sub.language))
                                }
                            }
                        }
                    }
                    if (restoreSid > 0) {
                        mpv?.let {
                            runCatching { it.setPropertyString("sub-visibility", "yes") }
                            runCatching { it.setPropertyString("sid", restoreSid.toString()) }
                        }
                    }
                    if (subDelayMs != 0L) {
                        mpv?.let { runCatching { it.setPropertyDouble("sub-delay", subDelayMs / 1000.0) } }
                    }
                    callback?.onReady()
                    callback?.onTracksChanged()
                    updateVideoAspect(notifyAlways = true)
                }
                MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                    updateVideoAspect(notifyAlways = true)
                    callback?.onTracksChanged()
                }
                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART,
                MPVLib.MpvEvent.MPV_EVENT_AUDIO_RECONFIG -> callback?.onTracksChanged()
                MPVLib.MpvEvent.MPV_EVENT_SHUTDOWN -> Unit
            }
        }

        override fun endFile(reason: Int, error: Int) {
            if (released || gen != coreGeneration) return
            val req = request ?: return
            // Ignore end-file events caused by zapping (loadfile replace).
            if (reason == MPVLib.MpvEndFileReason.STOP || isSwitching) return
            val activePath = runCatching { mpv?.getPropertyString("path") }.getOrNull()
            if (!activePath.isNullOrBlank() && activePath != req.url) return
            when (reason) {
                MPVLib.MpvEndFileReason.ERROR -> retryWithNextProfile(gen)
                MPVLib.MpvEndFileReason.EOF -> if (req.isLive) reloadLive(gen) else {
                    ended = true
                    callback?.onEnded()
                }
                // QUIT / REDIRECT are driven by us or handled by mpv itself.
                else -> Unit
            }
        }
    }
}
