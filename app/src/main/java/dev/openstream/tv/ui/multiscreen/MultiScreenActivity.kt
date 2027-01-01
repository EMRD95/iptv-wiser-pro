package dev.openstream.tv.ui.multiscreen

import dev.openstream.tv.ui.applyEdgeToEdgeInsets

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.databinding.ActivityMultiscreenBinding
import dev.openstream.tv.ui.common.Dialogs
import dev.openstream.tv.util.ParentalFilter
import dev.openstream.tv.util.isCategoryRestricted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class MultiScreenActivity : AppCompatActivity() {

    private lateinit var b: ActivityMultiscreenBinding
    private val db by lazy { container.db }
    private val prefs by lazy { container.prefs }
    private val repo by lazy { container.repo }
    private var profileId = 0L

    private class Slot {
        var playerView: PlayerView? = null
        var player: ExoPlayer? = null
        var label: TextView? = null
        var stream: LiveStreamEntity? = null
    }

    private val slots = List(4) { Slot() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMultiscreenBinding.inflate(layoutInflater)
        setContentView(b.root)
        applyEdgeToEdgeInsets(b.root)
        profileId = prefs.activeProfileId

        b.btnBack.setOnClickListener { finish() }
        val containers = listOf(b.slot0, b.slot1, b.slot2, b.slot3)
        containers.forEachIndexed { index, frame -> setupSlot(index, frame) }
    }

    private fun setupSlot(index: Int, frame: FrameLayout) {
        val slot = slots[index]
        val ctx = this
        val pv = PlayerView(ctx).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val label = TextView(ctx).apply {
            text = getString(R.string.multi_slot_empty)
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.BOTTOM or Gravity.START
            setPadding(24, 16, 24, 24)
            setBackgroundColor(Color.parseColor("#66000000"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        frame.clipToPadding = false
        frame.addView(pv)
        frame.addView(label)
        frame.isFocusable = true
        frame.isClickable = true
        frame.setOnClickListener { openPicker(index) }
        frame.setOnFocusChangeListener { v, hasFocus ->
            v.alpha = if (hasFocus) 1f else 0.92f
            frame.setBackgroundColor(if (hasFocus) Color.parseColor("#3D38BDF8") else Color.parseColor("#1B2440"))
        }
        slot.playerView = pv
        slot.label = label
    }

    private fun openPicker(index: Int) {
        lifecycleScope.launch {
            val parentalOn = ParentalFilter.isActive(prefs)
            val cats = withContext(Dispatchers.IO) {
                db.liveDao().categories(profileId).filter {
                    !parentalOn || !prefs.isCategoryRestricted("live", it.categoryId, it.restricted)
                }
            }
            if (cats.isEmpty()) {
                Dialogs.info(this@MultiScreenActivity, getString(R.string.multi_title), getString(R.string.error_no_content))
                return@launch
            }
            val labels = cats.map { it.name }
            Dialogs.list(this@MultiScreenActivity, getString(R.string.multi_pick), labels, -1) { catIdx ->
                lifecycleScope.launch {
                    val cat = cats.getOrNull(catIdx) ?: return@launch
                    val blocked = if (parentalOn) ParentalFilter.sqlBlockedArg(prefs, "live") else null
                    val channels = withContext(Dispatchers.IO) {
                        if (blocked != null) db.liveDao().streamsFiltered(profileId, cat.categoryId, blocked)
                        else db.liveDao().streams(profileId, cat.categoryId)
                    }
                    if (channels.isEmpty()) return@launch
                    Dialogs.list(
                        this@MultiScreenActivity,
                        cat.name,
                        channels.map { it.name },
                        -1
                    ) { chIdx ->
                        val ch = channels.getOrNull(chIdx) ?: return@list
                        playSlot(index, ch)
                    }
                }
            }
        }
    }

    private fun playSlot(index: Int, stream: LiveStreamEntity) {
        val slot = slots[index]
        slot.stream = stream
        slot.label?.text = stream.name
        val pv = slot.playerView ?: return
        slot.player?.release()
        val player = ExoPlayer.Builder(this).build()
        slot.player = player
        pv.player = player
        lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                val profile = db.profileDao().byId(profileId) ?: return@withContext null
                val url = try {
                    repo.resolvePlayUrl(profile, "live", stream.streamId, stream.url).orEmpty()
                } catch (_: Exception) {
                    ""
                }
                if (url.isBlank()) return@withContext null
                val ua = stream.userAgent.ifBlank { profile.userAgent.ifBlank { prefs.userAgent } }
                val headers = LinkedHashMap<String, String>()
                if (profile.type == "stalker") headers.putAll(repo.stalkerStreamHeaders(profile))
                if (stream.referer.isNotBlank()) headers["Referer"] = stream.referer
                Triple(url, ua, headers)
            } ?: return@launch
            val (url, ua, headers) = resolved
            val ds = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
            if (ua.isNotBlank()) ds.setUserAgent(ua)
            if (headers.isNotEmpty()) ds.setDefaultRequestProperties(headers)
            player.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(MediaItem.fromUri(url)))
            player.prepare()
            player.playWhenReady = true
        }
    }

    override fun onStop() {
        super.onStop()
        slots.forEach { it.player?.pause() }
    }

    override fun onStart() {
        super.onStart()
        slots.forEach { it.player?.play() }
    }

    override fun onDestroy() {
        slots.forEach {
            it.player?.release()
            it.player = null
            it.playerView?.player = null
        }
        super.onDestroy()
    }
}
