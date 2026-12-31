package dev.openstream.tv.ui.common

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import dev.openstream.tv.R
import dev.openstream.tv.data.db.AppDatabase
import dev.openstream.tv.data.prefs.AppPrefs
import dev.openstream.tv.notifications.ReminderScheduler
import dev.openstream.tv.util.Format
import dev.openstream.tv.util.ParentalFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shared EPG reminders list dialog (reused by both the profile sidebar and Settings). */
object RemindersDialog {

    fun show(activity: AppCompatActivity, db: AppDatabase, profileId: Long) {
        if (profileId == 0L) return
        activity.lifecycleScope.launch {
            val prefs = AppPrefs(activity)
            val list = withContext(Dispatchers.IO) {
                ParentalFilter.filterReminders(db, profileId, prefs, db.reminderDao().list(profileId))
            }
            if (list.isEmpty()) {
                Dialogs.info(
                    activity,
                    activity.getString(R.string.epg_reminders_title),
                    activity.getString(R.string.epg_reminders_empty)
                )
                return@launch
            }
            val labels = list.map { r ->
                Format.clockWithDay(r.startUtc) + "  " + r.programTitle +
                    (if (r.channelName.isNotBlank()) " · " + r.channelName else "")
            }
            Dialogs.list(activity, activity.getString(R.string.epg_reminders_title), labels, -1) { idx ->
                val r = list[idx]
                activity.lifecycleScope.launch {
                    db.reminderDao().delete(r.id)
                    ReminderScheduler.cancel(activity, r)
                    ToastHelper.show(activity, activity.getString(R.string.epg_reminder_removed))
                }
            }
        }
    }
}
