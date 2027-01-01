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
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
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

data class ExternalSubtitle(
    val url: String,
    val language: String = "",
    val label: String = ""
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

    fun prepare(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        startMs: Long,
        isLive: Boolean,
        bufferMs: Int,
        drmType: String = "",
        drmKey: String = "",
        manifestType: String = ""
    )
    fun setExternalSubtitles(subtitles: List<ExternalSubtitle>) {}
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
// DRM / #KODIPROP helper (pure Kotlin, JVM-testable, minSdk 21 safe)
// ---------------------------------------------------------------------------

object DrmHelper {
    private const val B64_URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /** Normalizes a #KODIPROP license_type (or infers ClearKey from inline key syntax). */
    fun normalizeScheme(rawType: String, rawKey: String = ""): String {
        val t = rawType.trim().lowercase()
        return when {
            t.contains("clearkey") -> "clearkey"
            t.contains("widevine") -> "widevine"
            t.contains("playready") -> "playready"
            t.isEmpty() && rawKey.isNotBlank() -> {
                val (clean, _) = parseLicenseKeyAndHeaders(rawKey)
                when {
                    clean.startsWith("{") -> "clearkey"
                    isHexKeyPairList(clean) -> "clearkey"
                    else -> ""
                }
            }
            else -> ""
        }
    }

    fun isHttpUrl(value: String): Boolean {
        val v = value.trim().lowercase()
        return v.startsWith("http://") || v.startsWith("https://")
    }

    /** Splits "https://license.example/wv|User-Agent=foo&Referer=bar|R{SSM}|" into (url, headers). */
    fun parseLicenseKeyAndHeaders(rawKey: String): Pair<String, Map<String, String>> {
        val trimmed = rawKey.trim()
        val pipeIdx = trimmed.indexOf('|')
        if (pipeIdx < 0) return trimmed to emptyMap()
        val keyPart = trimmed.substring(0, pipeIdx).trim()
        val rest = trimmed.substring(pipeIdx + 1)
        val headerSegment = rest.substringBefore('|')
        val headers = LinkedHashMap<String, String>()
        for (pair in headerSegment.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq).trim()
            val v = pair.substring(eq + 1).trim()
            if (k.isNotEmpty() && v.isNotEmpty()) headers[k] = v
        }
        return keyPart to headers
    }

    /** Converts ClearKey "kid_hex:key_hex[,kid2:key2]" or inline JWK JSON into JWK JSON bytes string. */
    fun buildClearKeyJson(rawKey: String): String? {
        val (clean, _) = parseLicenseKeyAndHeaders(rawKey)
        if (clean.isEmpty() || isHttpUrl(clean)) return null
        if (clean.startsWith("{")) return clean
        val keys = ArrayList<String>()
        for (entry in clean.split(',')) {
            val parts = entry.trim().split(':')
            if (parts.size != 2) continue
            val kidBytes = hexToBytes(parts[0]) ?: return null
            val keyBytes = hexToBytes(parts[1]) ?: return null
            if (kidBytes.isEmpty() || keyBytes.isEmpty()) return null
            keys.add("""{"kty":"oct","k":"${base64UrlNoPad(keyBytes)}","kid":"${base64UrlNoPad(kidBytes)}"}""")
        }
        if (keys.isEmpty()) return null
        return """{"keys":[${keys.joinToString(",")}],"type":"temporary"}"""
    }

    fun resolveMimeHint(url: String, manifestType: String): String {
        val m = manifestType.trim().lowercase()
        if (m == "mpd" || m == "dash") return "mpd"
        if (m == "hls" || m == "m3u8") return "hls"
        if (m == "ism" || m == "isml" || m == "ss" || m == "smoothstreaming") return "ss"
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".mpd") || path.contains("format=mpd") -> "mpd"
            path.endsWith(".m3u8") || path.contains("format=m3u8") -> "hls"
            path.endsWith(".ism/manifest") || path.endsWith(".isml/manifest") || path.endsWith(".ism") || path.endsWith(".isml") -> "ss"
            else -> ""
        }
    }

    private fun isHexKeyPairList(value: String): Boolean {
        val entries = value.split(',')
        if (entries.isEmpty()) return false
        return entries.all { entry ->
            val parts = entry.trim().split(':')
            parts.size == 2 && hexToBytes(parts[0]) != null && hexToBytes(parts[1]) != null
        }
    }

    private fun hexToBytes(raw: String): ByteArray? {
        val clean = raw.trim().replace("-", "").replace(" ", "").removePrefix("0x").removePrefix("0X")
        if (clean.isEmpty() || (clean.length and 1) != 0) return null
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    internal fun base64UrlNoPad(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val has1 = i + 1 < bytes.size
            val has2 = i + 2 < bytes.size
            val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
            sb.append(B64_URL[(b0 ushr 2) and 0x3F])
            sb.append(B64_URL[((b0 shl 4) or (b1 ushr 4)) and 0x3F])
            if (has1) sb.append(B64_URL[((b1 shl 2) or (b2 ushr 6)) and 0x3F])
            if (has2) sb.append(B64_URL[b2 and 0x3F])
            i += 3
        }
        return sb.toString()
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
    private var lastHeaders: Map<String, String> = emptyMap()
    private var lastDrmType: String = ""
    private var lastDrmKey: String = ""
    private var lastManifestType: String = ""
    private var pendingExternalSubtitles: List<ExternalSubtitle> = emptyList()

    override fun setExternalSubtitles(subtitles: List<ExternalSubtitle>) {
        pendingExternalSubtitles = subtitles
    }

    private fun subtitleMimeType(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            path.endsWith(".ttml") || path.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    private fun buildMediaItem(
        url: String,
        headers: Map<String, String>,
        drmScheme: String,
        drmKey: String,
        manifestType: String,
        useLocalClearKey: Boolean
    ): MediaItem {
        val builder = MediaItem.Builder().setUri(url)
        when (DrmHelper.resolveMimeHint(url, manifestType)) {
            "mpd" -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
            "hls" -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            "ss" -> builder.setMimeType(MimeTypes.APPLICATION_SS)
        }
        if (!useLocalClearKey && drmScheme.isNotEmpty() && drmKey.isNotBlank()) {
            val uuid = when (drmScheme) {
                "widevine" -> C.WIDEVINE_UUID
                "playready" -> C.PLAYREADY_UUID
                "clearkey" -> C.CLEARKEY_UUID
                else -> null
            }
            val (licenseUrl, licenseHeaders) = DrmHelper.parseLicenseKeyAndHeaders(drmKey)
            if (uuid != null && DrmHelper.isHttpUrl(licenseUrl)) {
                val merged = LinkedHashMap<String, String>()
                merged.putAll(headers)
                merged.putAll(licenseHeaders)
                val drmCfg = MediaItem.DrmConfiguration.Builder(uuid)
                    .setLicenseUri(licenseUrl)
                    .setMultiSession(true)
                    .apply { if (merged.isNotEmpty()) setLicenseRequestHeaders(merged) }
                    .build()
                builder.setDrmConfiguration(drmCfg)
            }
        }
        if (pendingExternalSubtitles.isNotEmpty()) {
            val configs = pendingExternalSubtitles.mapNotNull { sub ->
                val uri = runCatching { Uri.parse(sub.url) }.getOrNull() ?: return@mapNotNull null
                MediaItem.SubtitleConfiguration.Builder(uri)
                    .setMimeType(subtitleMimeType(sub.url))
                    .apply {
                        if (sub.language.isNotBlank()) setLanguage(sub.language)
                        if (sub.label.isNotBlank()) setLabel(sub.label)
                    }
                    .build()
            }
            if (configs.isNotEmpty()) builder.setSubtitleConfigurations(configs)
        }
        return builder.build()
    }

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
        this.startMs = startMs.coerceAtLeast(0)
        currentVideoAspect = 0f
        val drmScheme = DrmHelper.normalizeScheme(drmType, drmKey)
        val clearKeyJson = if (drmScheme == "clearkey") DrmHelper.buildClearKeyJson(drmKey) else null
        val useLocalClearKey = clearKeyJson != null

        val defaultSubLang = dev.openstream.tv.data.prefs.AppPrefs(context).subtitleLanguage.trim()
        val preferredAudio = dev.openstream.tv.util.Languages.preferredAudioLanguages(context)
        val existing = player
        if (existing != null &&
            lastUserAgent == userAgent &&
            lastHeaders == headers &&
            lastDrmType == drmScheme &&
            lastDrmKey == drmKey &&
            lastManifestType == manifestType
        ) {
            audioGroups = emptyList()
            subtitleGroups = emptyList()
            applyDefaultTrackSelection(existing, defaultSubLang, preferredAudio)
            val item = buildMediaItem(url, headers, drmScheme, drmKey, manifestType, useLocalClearKey)
            existing.setMediaItem(item, this.startMs)
            existing.setPlaybackSpeed(speed.coerceAtLeast(0.25f))
            existing.volume = if (muted) 0f else 1f
            existing.prepare()
            existing.playWhenReady = true
            return
        }
        releasePlayer()
        lastUserAgent = userAgent
        lastHeaders = headers
        lastDrmType = drmScheme
        lastDrmKey = drmKey
        lastManifestType = manifestType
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
            .apply { if (headers.isNotEmpty()) setDefaultRequestProperties(headers) }
        val mediaSourceFactory = DefaultMediaSourceFactory(httpFactory)
        if (clearKeyJson != null) {
            val drmManager = DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .setMultiSession(true)
                .build(LocalMediaDrmCallback(clearKeyJson.toByteArray(Charsets.UTF_8)))
            mediaSourceFactory.setDrmSessionManagerProvider { drmManager }
        }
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
        applyDefaultTrackSelection(p, defaultSubLang, preferredAudio)
        val item = buildMediaItem(url, headers, drmScheme, drmKey, manifestType, useLocalClearKey)
        p.setMediaItem(item, this.startMs)
        p.setPlaybackSpeed(speed.coerceAtLeast(0.25f))
        p.volume = if (muted) 0f else 1f
        p.prepare()
        p.playWhenReady = true
    }

    private fun applyDefaultTrackSelection(p: ExoPlayer, defaultSubLang: String, preferredAudio: List<String>) {
        val builder = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (preferredAudio.isNotEmpty()) {
            builder.setPreferredAudioLanguages(*preferredAudio.toTypedArray())
        }
        if (defaultSubLang.isBlank()) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setPreferredTextLanguage(null)
        } else {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setPreferredTextLanguage(defaultSubLang)
        }
        p.trackSelectionParameters = builder.build()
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

object EngineSelector {
    const val MODE_AUTO = "auto"
    const val MODE_MPV = "mpv"
    const val MODE_EXO = "exo"

    /**
     * Resolves the concrete playback engine ("mpv" or "exo").
     * - "mpv" and "exo" are strict user pins (never silently overridden).
     * - "auto" picks ExoPlayer for DRM, SmoothStreaming (.ism/.isml), and DASH (.mpd),
     *   and libmpv for everything else (MPEG-TS, HLS, MP4, MKV, AC3/EAC3/DTS/MP2, DVB/PGS subs).
     */
    fun resolve(
        preference: String,
        url: String,
        drmType: String = "",
        drmKey: String = "",
        manifestType: String = "",
        mpvAvailable: Boolean = true
    ): String {
        if (!mpvAvailable) return MODE_EXO
        return when (preference) {
            MODE_MPV -> MODE_MPV
            MODE_EXO -> MODE_EXO
            else -> {
                val hasDrm = DrmHelper.normalizeScheme(drmType, drmKey).isNotBlank() && drmKey.isNotBlank()
                val mimeHint = DrmHelper.resolveMimeHint(url, manifestType)
                if (hasDrm || mimeHint == "ss" || mimeHint == "mpd") MODE_EXO else MODE_MPV
            }
        }
    }
}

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
