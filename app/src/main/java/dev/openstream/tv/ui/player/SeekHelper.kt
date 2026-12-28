package dev.openstream.tv.ui.player

/**
 * Pure progressive time-based seek calculator for TV remote / media-key scrubbing.
 * Tap starts at 30 s; holding accelerates smoothly through 60 s -> 2 min -> 5 min steps.
 */
object SeekHelper {
    const val BASE_STEP_MS = 30_000L

    fun stepMs(repeatCount: Int): Long = when {
        repeatCount <= 2 -> 30_000L
        repeatCount <= 6 -> 60_000L
        repeatCount <= 12 -> 120_000L
        else -> 300_000L
    }

    fun applyStep(basePosMs: Long, durationMs: Long, direction: Int, repeatCount: Int): Long {
        val delta = stepMs(repeatCount) * direction.coerceIn(-1, 1)
        val raw = (basePosMs + delta).coerceAtLeast(0L)
        return if (durationMs > 0L) raw.coerceAtMost(durationMs) else raw
    }

    fun formatDelta(deltaMs: Long): String {
        val sign = if (deltaMs >= 0L) "+" else "−"
        val absSecs = kotlin.math.abs(deltaMs) / 1000L
        val m = absSecs / 60L
        val s = absSecs % 60L
        return if (m > 0L) String.format(java.util.Locale.US, "%s%d:%02d", sign, m, s)
        else String.format(java.util.Locale.US, "%s%ds", sign, s)
    }
}
