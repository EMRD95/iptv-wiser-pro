package dev.openstream.tv.ui.epg

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.openstream.tv.R
import dev.openstream.tv.container
import dev.openstream.tv.data.db.EpgEntity
import dev.openstream.tv.data.db.LiveStreamEntity
import dev.openstream.tv.data.db.ReminderEntity
import dev.openstream.tv.databinding.ActivityEpgBinding
import dev.openstream.tv.notifications.ReminderScheduler
import dev.openstream.tv.ui.Nav
import dev.openstream.tv.ui.applyEdgeToEdgeInsets
import dev.openstream.tv.ui.adapters.ChipAdapter
import dev.openstream.tv.ui.adapters.ProgramAdapter
import dev.openstream.tv.ui.adapters.ProgramRow
import dev.openstream.tv.ui.common.ToastHelper
import dev.openstream.tv.util.Format
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class EpgActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_CHANNEL_ID = "channel_id"
        const val EXTRA_STREAM_ID = "stream_id"
    }

    private lateinit var b: ActivityEpgBinding
    private val db by lazy { container.db }
    private val prefs by lazy { container.prefs }
    private val repo by lazy { container.repo }

    private var profileId = 0L
    private var selectedChannelId = ""
    private var selectedStreamId = ""
    private var days: List<Long> = emptyList()
    private var dayIndex = 1
    private var channels: List<LiveStreamEntity> = emptyList()
    private var programs: List<EpgEntity> = emptyList()
    private var reminders: List<ReminderEntity> = emptyList()

    private var channelAdapter: ChannelAdapterMini? = null
    private var programAdapter: ProgramAdapter? = null
    private var dayAdapter: ChipAdapter? = null
    private var selectedIndex: Int = -1

    inner class ChannelAdapterMini : RecyclerView.Adapter<ChannelAdapterMini.VH>() {
        inner class VH(val binding: dev.openstream.tv.databinding.ItemCategoryBinding) : RecyclerView.ViewHolder(binding.root)

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = channels[position].id

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
            return VH(dev.openstream.tv.databinding.ItemCategoryBinding.inflate(layoutInflater, parent, false))
        }

        override fun getItemCount(): Int = channels.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ch = channels[position]
            holder.binding.categoryName.text = ch.name
            holder.binding.categoryCount.visibility = View.GONE
            holder.binding.categoryRoot.isSelected = ch.epgChannelId == selectedChannelId
            holder.binding.categoryRoot.setOnClickListener { selectChannel(ch, holder.bindingAdapterPosition) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityEpgBinding.inflate(layoutInflater)
        setContentView(b.root)
        applyEdgeToEdgeInsets(b.root)

        profileId = intent.getLongExtra(EXTRA_PROFILE_ID, prefs.activeProfileId)
        selectedChannelId = intent.getStringExtra(EXTRA_CHANNEL_ID) ?: ""
        selectedStreamId = intent.getStringExtra(EXTRA_STREAM_ID) ?: ""
        b.btnBack.setOnClickListener { finish() }

        val today = Format.startOfDay(System.currentTimeMillis())
        days = (-1..6).map { today + it * Format.DAY }
        dayIndex = 1

        dayAdapter = ChipAdapter(
            days.map {
                Format.dayLabel(
                    it,
                    todayLabel = getString(R.string.day_today),
                    yesterdayLabel = getString(R.string.day_yesterday),
                    tomorrowLabel = getString(R.string.day_tomorrow)
                )
            },
            dayIndex
        ) { idx ->
            dayIndex = idx
            dayAdapter?.setSelected(idx)
            loadPrograms()
        }
        b.days.layoutManager = LinearLayoutManager(this, RecyclerView.HORIZONTAL, false)
        b.days.adapter = dayAdapter

        channelAdapter = ChannelAdapterMini()
        b.channels.layoutManager = LinearLayoutManager(this)
        // Disable change animations so selecting a channel never drops D-pad focus or jumps scroll on Android TV.
        b.channels.itemAnimator = null
        b.channels.adapter = channelAdapter

        programAdapter = ProgramAdapter(
            onClick = { row -> showProgramDialog(row) },
            onLongClick = { row -> toggleReminder(row) }
        )
        b.programs.layoutManager = LinearLayoutManager(this)
        b.programs.adapter = programAdapter

        lifecycleScope.launch { loadChannels() }
    }

    private suspend fun loadChannels() {
        val blocked = if (ParentalFilter.isActive(prefs)) ParentalFilter.sqlBlockedArg(prefs, "live") else null
        val all = withContext(Dispatchers.IO) {
            dev.openstream.tv.ui.live.LiveEpgFilter.streams(db, profileId, "", epgOnly = true, blockedCats = blocked)
                .distinctBy { it.epgChannelId }
        }
        channels = all
        if (selectedChannelId.isBlank() || all.none { it.epgChannelId == selectedChannelId }) {
            selectedChannelId = all.firstOrNull()?.epgChannelId ?: ""
            selectedStreamId = all.firstOrNull()?.streamId ?: ""
        }
        if (selectedStreamId.isBlank()) {
            selectedStreamId = all.firstOrNull { it.epgChannelId == selectedChannelId }?.streamId ?: ""
        }
        selectedIndex = all.indexOfFirst { it.epgChannelId == selectedChannelId }
        if (all.isEmpty()) {
            b.empty.visibility = View.VISIBLE
            b.empty.text = getString(R.string.epg_no_channels)
            b.programs.visibility = View.GONE
            return
        }
        channelAdapter?.notifyDataSetChanged()
        if (selectedIndex >= 0) {
            b.channels.post {
                (b.channels.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(selectedIndex, 80)
                b.channels.post {
                    b.channels.findViewHolderForAdapterPosition(selectedIndex)?.itemView?.requestFocus()
                }
            }
        }
        loadPrograms()
    }

    private fun selectChannel(ch: LiveStreamEntity, newPos: Int) {
        if (ch.epgChannelId == selectedChannelId && newPos == selectedIndex) {
            loadPrograms()
            return
        }
        val prevIndex = selectedIndex
        val resolvedPos = if (newPos in channels.indices) newPos else channels.indexOfFirst { it.epgChannelId == ch.epgChannelId }
        selectedChannelId = ch.epgChannelId
        selectedStreamId = ch.streamId
        selectedIndex = resolvedPos
        // Update selection in-place (never notifyDataSetChanged) so scroll & TV D-pad focus stay on this exact row.
        if (prevIndex in channels.indices) {
            val vh = b.channels.findViewHolderForAdapterPosition(prevIndex) as? ChannelAdapterMini.VH
            if (vh != null) vh.binding.categoryRoot.isSelected = false
            else channelAdapter?.notifyItemChanged(prevIndex)
        }
        if (resolvedPos in channels.indices) {
            val vh = b.channels.findViewHolderForAdapterPosition(resolvedPos) as? ChannelAdapterMini.VH
            if (vh != null) vh.binding.categoryRoot.isSelected = true
            else channelAdapter?.notifyItemChanged(resolvedPos)
        }
        loadPrograms()
    }

    private fun loadPrograms() {
        val start = days[dayIndex]
        val end = start + Format.DAY
        lifecycleScope.launch {
            programs = withContext(Dispatchers.IO) {
                db.epgDao().forChannel(profileId, selectedChannelId, start).filter { it.startUtc < end }
            }
            reminders = withContext(Dispatchers.IO) { db.reminderDao().list(profileId) }
            renderPrograms()
        }
    }

    private fun renderPrograms() {
        val now = System.currentTimeMillis()
        val current = programs.firstOrNull { it.startUtc <= now && it.endUtc > now }
        val rows = programs.map { p ->
            ProgramRow(
                title = p.title,
                desc = p.desc,
                startUtc = p.startUtc,
                endUtc = p.endUtc,
                channelId = p.channelId,
                hasReminder = hasReminder(p),
                key = p.id.toString()
            )
        }
        programAdapter?.submit(rows, current?.id?.toString())
        val name = channels.firstOrNull { it.epgChannelId == selectedChannelId }?.name ?: selectedChannelId
        b.selectedChannel.text = name
        b.empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        b.empty.text = getString(R.string.epg_no_programs)
        b.programs.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun hasReminder(p: EpgEntity): Boolean =
        reminders.any { it.channelId == selectedChannelId && it.programTitle == p.title && it.startUtc == p.startUtc }

    private fun programFromRow(row: ProgramRow): EpgEntity? =
        programs.firstOrNull { it.id.toString() == row.key }

    private fun toggleReminder(row: ProgramRow) {
        val p = programFromRow(row) ?: return
        if (hasReminder(p)) {
            removeReminder(p)
            ToastHelper.show(this, getString(R.string.epg_reminder_removed))
        } else {
            addReminder(p)
            ToastHelper.show(this, getString(R.string.epg_reminder_set, p.title))
        }
        loadPrograms()
    }

    private fun addReminder(p: EpgEntity) {
        lifecycleScope.launch {
            val channelName = channels.firstOrNull { it.epgChannelId == selectedChannelId }?.name ?: ""
            val reminder = ReminderEntity(
                profileId = profileId,
                channelId = selectedChannelId,
                streamId = selectedStreamId,
                channelName = channelName,
                programTitle = p.title,
                startUtc = p.startUtc,
                minutesBefore = prefs.reminderMinutesBefore
            )
            val id = db.reminderDao().insert(reminder)
            ReminderScheduler.schedule(this@EpgActivity, reminder.copy(id = id), channelName, selectedChannelId, selectedStreamId)
        }
    }

    private fun removeReminder(p: EpgEntity) {
        lifecycleScope.launch {
            val existing = db.reminderDao().find(profileId, selectedChannelId, p.title, p.startUtc)
            if (existing != null) {
                db.reminderDao().delete(existing.id)
                ReminderScheduler.cancel(this@EpgActivity, existing)
            }
        }
    }

    private fun showProgramDialog(row: ProgramRow) {
        val p = programFromRow(row) ?: return
        val now = System.currentTimeMillis()
        val isNow = p.startUtc <= now && p.endUtc > now
        val channel = channels.firstOrNull { it.epgChannelId == selectedChannelId }
        val options = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        if (isNow && channel != null) {
            options.add(getString(R.string.epg_watch))
            actions.add { Nav.playLive(this, profileId, channel) }
        }
        if (channel != null && channel.tvArchive && p.endUtc < now) {
            options.add(getString(R.string.catch_up))
            actions.add { playCatchup(channel, p) }
        }
        if (hasReminder(p)) {
            options.add(getString(R.string.epg_remove_reminder))
            actions.add { toggleReminder(row) }
        } else if (p.startUtc > now) {
            options.add(getString(R.string.epg_set_reminder))
            actions.add { toggleReminder(row) }
        }
        options.add(getString(R.string.epg_program_details))
        actions.add { showProgramDetails(p, channel) }

        MaterialAlertDialogBuilder(this)
            .setTitle(p.title)
            .setItems(options.toTypedArray()) { d, which ->
                d.dismiss()
                actions.getOrNull(which)?.invoke()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showProgramDetails(p: EpgEntity, channel: LiveStreamEntity?) {
        val msg = buildString {
            appendLine("${Format.clockWithDay(p.startUtc)} - ${Format.clock(p.endUtc)}")
            if (channel != null) appendLine("${getString(R.string.tab_live)}: ${channel.name}")
            appendLine()
            appendLine(p.desc.ifBlank { getString(R.string.details_no_plot) })
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(p.title)
            .setMessage(msg)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun playCatchup(channel: LiveStreamEntity, p: EpgEntity) {
        lifecycleScope.launch {
            val profile = db.profileDao().byId(profileId) ?: return@launch
            if (profile.type == "m3u") {
                ToastHelper.show(this@EpgActivity, getString(R.string.catch_up_unavailable))
                return@launch
            }
            val durationMin = ((p.endUtc - p.startUtc) / 60000L).toInt().coerceAtLeast(1)
            val url = try {
                repo.resolveCatchupUrl(profile, channel, p.startUtc, durationMin)
            } catch (_: Exception) {
                null
            }
            if (url.isNullOrBlank()) {
                ToastHelper.show(this@EpgActivity, getString(R.string.catch_up_unavailable))
                return@launch
            }
            startActivity(
                dev.openstream.tv.ui.player.PlayerActivity.intent(
                    ctx = this@EpgActivity,
                    kind = dev.openstream.tv.ui.player.PlayerActivity.KIND_LIVE,
                    profileId = profileId,
                    streamId = channel.streamId,
                    title = p.title,
                    subtitle = getString(R.string.catch_up) + " · " + channel.name,
                    icon = channel.icon,
                    categoryId = channel.categoryId,
                    epgChannelId = channel.epgChannelId,
                    url = url,
                    urlIsResolved = true
                )
            )
        }
    }
}
