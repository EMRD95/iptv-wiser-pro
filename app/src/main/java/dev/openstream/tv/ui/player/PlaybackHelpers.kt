package dev.openstream.tv.ui.player

import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Pure helpers for Picture-in-Picture and random channel surfing (kept framework-free for unit tests).
 */
object PipHelper {
    // Android enforces aspect ratios in [1/2.39, 2.39] for PictureInPictureParams.
    private const val MIN_ASPECT = 0.42f
    private const val MAX_ASPECT = 2.38f

    /** Returns (numerator, denominator) clamped safely for Android `Rational`. */
    fun clampedAspectRatio(videoAspect: Float): Pair<Int, Int> {
        val safe = if (videoAspect.isFinite() && videoAspect > 0f) {
            videoAspect.coerceIn(MIN_ASPECT, MAX_ASPECT)
        } else {
            16f / 9f
        }
        return (safe * 1000f).roundToInt().coerceAtLeast(1) to 1000
    }
}

/**
 * Non-repeating random channel selector with a back-history stack so Prev returns
 * through previously surfed random channels.
 */
class ShuffleQueue(private val random: Random = Random.Default) {
    private val visited = HashSet<Int>()
    private val history = ArrayDeque<Int>()

    fun next(size: Int, currentIndex: Int): Int {
        if (size <= 0) return 0
        if (size == 1) return 0
        if (currentIndex in 0 until size) {
            visited.add(currentIndex)
            if (history.lastOrNull() != currentIndex) {
                history.addLast(currentIndex)
                if (history.size > 100) history.removeFirst()
            }
        }
        if (visited.size >= size) {
            visited.clear()
            if (currentIndex in 0 until size) visited.add(currentIndex)
        }
        val picked = if (visited.size * 2 < size) {
            // O(1) rejection sampling avoids allocating a giant list for 10k-50k channel playlists.
            var r = random.nextInt(size)
            while (r in visited) {
                r = random.nextInt(size)
            }
            r
        } else {
            val candidates = (0 until size).filter { it !in visited }
            if (candidates.isNotEmpty()) candidates[random.nextInt(candidates.size)]
            else (currentIndex + 1) % size
        }
        visited.add(picked)
        return picked
    }

    fun prev(): Int? = if (history.isEmpty()) null else history.removeLast()

    fun peekPrev(): Int? = history.lastOrNull()

    /**
     * Picks a random unvisited index without mutating history/visited, so a cancelled swipe
     * never corrupts the shuffle order. Call [commit] when the user completes the swipe.
     */
    fun peekNext(size: Int, currentIndex: Int): Int {
        if (size <= 0) return 0
        if (size == 1) return 0
        val resetNeeded = visited.size >= size || (visited.size == size - 1 && currentIndex in 0 until size && currentIndex !in visited)
        val blocked = if (resetNeeded) setOf(currentIndex) else (visited + currentIndex)
        if (blocked.size * 2 < size) {
            var r = random.nextInt(size)
            while (r in blocked) r = random.nextInt(size)
            return r
        }
        val candidates = (0 until size).filter { it !in blocked }
        return if (candidates.isNotEmpty()) candidates[random.nextInt(candidates.size)]
        else (currentIndex + 1) % size
    }

    fun commit(size: Int, pickedIndex: Int, fromIndex: Int) {
        if (size <= 0) return
        if (fromIndex in 0 until size) {
            visited.add(fromIndex)
            if (history.lastOrNull() != fromIndex) {
                history.addLast(fromIndex)
                if (history.size > 100) history.removeFirst()
            }
        }
        if (visited.size >= size) {
            visited.clear()
            if (fromIndex in 0 until size) visited.add(fromIndex)
        }
        if (pickedIndex in 0 until size) visited.add(pickedIndex)
    }

    fun reset() {
        visited.clear()
        history.clear()
    }
}

/** Pure swipe physics decision helper for vertical channel surfing. */
object SwipePhysics {
    private const val COMMIT_DISTANCE_FRACTION = 0.22f
    private const val COMMIT_VELOCITY_PX_S = 900f

    fun shouldCommit(dy: Float, velocityY: Float, containerHeight: Int): Boolean {
        if (containerHeight <= 0) return false
        if (kotlin.math.abs(dy) >= containerHeight * COMMIT_DISTANCE_FRACTION) return true
        return kotlin.math.abs(velocityY) >= COMMIT_VELOCITY_PX_S && (dy * velocityY > 0f)
    }
}
