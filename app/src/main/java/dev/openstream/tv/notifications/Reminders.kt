package dev.openstream.tv.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.openstream.tv.container
import dev.openstream.tv.data.db.ReminderEntity
import dev.openstream.tv.util.Format
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.random.Random

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return
        val body = intent.getStringExtra(EXTRA_BODY) ?: ""
        val profileId = intent.getLongExtra(EXTRA_PROFILE_ID, 0L)
        val streamId = intent.getStringExtra(EXTRA_STREAM_ID) ?: ""
        val channelId = intent.getStringExtra(EXTRA_CHANNEL_ID) ?: ""
        val reminderId = intent.getLongExtra(EXTRA_REMINDER_ID, -1L)
        NotificationHelper.showReminder(
            context = context,
            notificationId = (reminderId.takeIf { it > 0 } ?: Random.nextInt(1000, 999999)).toInt(),
            title = title,
            body = body,
            profileId = profileId,
            streamId = streamId,
            channelId = channelId
        )
        if (reminderId > 0) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    context.container.repo.db.reminderDao().delete(reminderId)
                } catch (_: Exception) {
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    companion object {
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_STREAM_ID = "stream_id"
        const val EXTRA_CHANNEL_ID = "channel_id"
        const val EXTRA_REMINDER_ID = "reminder_id"
    }
}

class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ReminderScheduler.rescheduleAll(context)
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}

object ReminderScheduler {

    fun schedule(context: Context, reminder: ReminderEntity, channelName: String, channelId: String, streamId: String) {
        val triggerAt = reminder.startUtc - reminder.minutesBefore * 60_000L
        if (triggerAt <= System.currentTimeMillis()) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending = pendingIntent(context, reminder, channelName, channelId, streamId)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            }
        } catch (e: SecurityException) {
            am.set(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        }
    }

    fun cancel(context: Context, reminder: ReminderEntity) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pendingIntent(context, reminder, "", "", ""))
    }

    suspend fun rescheduleAll(context: Context) {
        val dao = context.container.repo.db.reminderDao()
        val now = System.currentTimeMillis()
        for (r in dao.all()) {
            if (r.startUtc - r.minutesBefore * 60_000L > now) {
                schedule(context, r, r.channelName, r.channelId, r.streamId)
            } else if (r.startUtc < now - Format.DAY) {
                dao.delete(r.id)
            }
        }
    }

    private fun pendingIntent(
        context: Context,
        reminder: ReminderEntity,
        channelName: String,
        channelId: String,
        streamId: String
    ): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra(ReminderReceiver.EXTRA_TITLE, reminder.programTitle)
            putExtra(
                ReminderReceiver.EXTRA_BODY,
                context.getString(
                    dev.openstream.tv.R.string.epg_reminder_notif_body,
                    Format.clock(reminder.startUtc),
                    channelName.ifBlank { reminder.channelName }
                )
            )
            putExtra(ReminderReceiver.EXTRA_PROFILE_ID, reminder.profileId)
            putExtra(ReminderReceiver.EXTRA_STREAM_ID, streamId.ifBlank { reminder.streamId })
            putExtra(ReminderReceiver.EXTRA_CHANNEL_ID, channelId.ifBlank { reminder.channelId })
            putExtra(ReminderReceiver.EXTRA_REMINDER_ID, reminder.id)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getBroadcast(context, reminder.id.toInt().coerceAtLeast(1), intent, flags)
    }
}
