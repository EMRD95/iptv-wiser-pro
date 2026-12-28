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
 * Non-repeating random channel selector with a cursor-based back/forward timeline so Prev
 * returns through previously surfed random channels and Next replays the exact same path forward.
 */
class ShuffleQueue(private val random: Random = Random.Default) {
    private val visited = HashSet<Int>()
    private val timeline = ArrayList<Int>()
    private var cursor = -1

    private fun ensureOrigin(size: Int, currentIndex: Int) {
        if (cursor < 0 && currentIndex in 0 until size) {
            timeline.add(currentIndex)
            cursor = 0
            visited.add(currentIndex)
        }
    }

    private fun pickFresh(size: Int, currentIndex: Int): Int {
        if (visited.size >= size) {
            visited.clear()
            if (currentIndex in 0 until size) visited.add(currentIndex)
        }
        return if (visited.size * 2 < size) {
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
    }

    private fun appendToTimeline(index: Int) {
        timeline.add(index)
        if (timeline.size > MAX_HISTORY) {
            timeline.removeAt(0)
        }
        cursor = timeline.lastIndex
    }

    fun next(size: Int, currentIndex: Int): Int {
        if (size <= 0) return 0
        if (size == 1) return 0
        ensureOrigin(size, currentIndex)
        if (cursor >= 0 && cursor < timeline.lastIndex) {
            cursor++
            return timeline[cursor]
        }
        val picked = pickFresh(size, currentIndex)
        visited.add(picked)
        appendToTimeline(picked)
        return picked
    }

    fun prev(): Int? {
        if (cursor <= 0) return null
        cursor--
        return timeline[cursor]
    }

    fun peekPrev(): Int? = if (cursor <= 0) null else timeline[cursor - 1]

    /**
     * Returns the next channel in the forward timeline if the user went back, otherwise picks
     * a random unvisited index without mutating state (call [commit] when a swipe finishes).
     */
    fun peekNext(size: Int, currentIndex: Int): Int {
        if (size <= 0) return 0
        if (size == 1) return 0
        if (cursor >= 0 && cursor < timeline.lastIndex) {
            return timeline[cursor + 1]
        }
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
        if (size <= 0 || pickedIndex !in 0 until size) return
        ensureOrigin(size, fromIndex)
        if (cursor >= 0 && cursor < timeline.lastIndex && timeline[cursor + 1] == pickedIndex) {
            cursor++
            return
        }
        if (cursor >= 0 && cursor < timeline.lastIndex) {
            timeline.subList(cursor + 1, timeline.size).clear()
        }
        if (visited.size >= size) {
            visited.clear()
            if (fromIndex in 0 until size) visited.add(fromIndex)
        }
        visited.add(pickedIndex)
        appendToTimeline(pickedIndex)
    }

    fun reset() {
        visited.clear()
        timeline.clear()
        cursor = -1
    }

    companion object {
        private const val MAX_HISTORY = 200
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
