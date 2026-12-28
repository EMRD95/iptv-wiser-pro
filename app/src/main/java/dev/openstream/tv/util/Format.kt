package dev.openstream.tv.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object Format {

    fun clock(ms: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val sdf = SimpleDateFormat("HH:mm", Locale.US)
        sdf.timeZone = tz
        return sdf.format(Date(ms))
    }

    fun clockWithDay(ms: Long): String {
        val now = Calendar.getInstance()
        val other = Calendar.getInstance().apply { timeInMillis = ms }
        val sameDay = now.get(Calendar.YEAR) == other.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == other.get(Calendar.DAY_OF_YEAR)
        val sdf = SimpleDateFormat(if (sameDay) "HH:mm" else "EEE HH:mm", Locale.US)
        return sdf.format(Date(ms))
    }

    fun dateShort(ms: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return sdf.format(Date(ms))
    }

    fun dateOnly(ms: Long): String {
        val sdf = SimpleDateFormat("dd MMM yyyy", Locale.US)
        return sdf.format(Date(ms))
    }

    fun dayLabel(
        dayStartMs: Long,
        todayLabel: String = "Today",
        yesterdayLabel: String = "Yesterday",
        tomorrowLabel: String = "Tomorrow",
        locale: Locale = Locale.getDefault()
    ): String {
        val today = startOfDay(System.currentTimeMillis())
        val diffDays = ((dayStartMs - today) / DAY).toInt()
        return when (diffDays) {
            0 -> todayLabel
            -1 -> yesterdayLabel
            1 -> tomorrowLabel
            else -> SimpleDateFormat("EEE dd MMM", locale).format(Date(dayStartMs))
        }
    }

    /** Format a duration in ms as m:ss or h:mm:ss. */
    fun duration(ms: Long): String {
        if (ms <= 0) return "00:00"
        val totalSecs = ms / 1000
        val h = totalSecs / 3600
        val m = (totalSecs % 3600) / 60
        val s = totalSecs % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    /** Format a duration in seconds as "1h 32m" or "45 min". */
    fun durationHuman(secs: Int): String {
        if (secs <= 0) return ""
        val h = secs / 3600
        val m = (secs % 3600) / 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m} min"
        }
    }

    fun startOfDay(ms: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = ms
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun epochSecondsToMillis(value: Long): Long {
        return if (value <= 0) 0L else if (value < 10_000_000_000L) value * 1000L else value
    }

    const val DAY = 24 * 60 * 60 * 1000L

    fun ratingStars(rating: String): String {
        val r = rating.trim().toDoubleOrNull() ?: return ""
        if (!r.isFinite() || r <= 0.0 || r > 10.0) return ""
        return String.format(Locale.US, "%.1f", r)
    }

    /** Format a network transfer rate in bytes/sec as compact KB/s or MB/s. */
    fun netRate(bytesPerSec: Long): String {
        val b = bytesPerSec.coerceAtLeast(0L)
        return when {
            b >= 1_048_576L -> String.format(Locale.US, "%.1f MB/s", b / 1_048_576.0)
            else -> "${(b / 1024.0).let { kotlin.math.round(it).toLong() }} KB/s"
        }
    }
}
