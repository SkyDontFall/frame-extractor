package com.tailgunnerx.frameextractor

/** Where playback is after some elapsed time, and whether it has reached the last frame. */
data class PlaybackTick(val positionUs: Long, val finished: Boolean)

/**
 * Frame positions of one video. All stepping, snapping and end-of-video decisions live here.
 *
 * The end is the last frame's timestamp, not the container duration: the last frame usually starts
 * before the duration, so comparing positions with the duration may never succeed.
 * Without timestamps, positions fall back to an assumed 30 fps over [durationUs].
 */
class FrameTimeline(timestampsUs: LongArray, private val durationUs: Long) {
    private val frames = timestampsUs.filter { it >= 0 }.distinct().sorted().toLongArray()

    val startUs: Long = if (frames.isEmpty()) 0L else frames.first()
    val endUs: Long = if (frames.isEmpty()) durationUs else frames.last()

    /** Position of the frame closest to [us]. */
    fun snap(us: Long): Long = if (frames.isEmpty()) us.coerceIn(0L, durationUs) else frames[nearestIndex(us)]

    fun step(us: Long, count: Int): Long =
        if (frames.isEmpty()) (us + count * FALLBACK_FRAME_US).coerceIn(0L, durationUs)
        else frames[(nearestIndex(us) + count).coerceIn(0, frames.lastIndex)]

    fun isAtEnd(us: Long): Boolean = snap(us) >= endUs

    /** One-based number of the frame closest to [us]. */
    fun frameNumber(us: Long): Int =
        if (frames.isEmpty()) (us / FALLBACK_FRAME_US).toInt() + 1 else nearestIndex(us) + 1

    /** Position is derived from elapsed time, so late ticks skip frames without drifting or passing the end. */
    fun playbackAt(fromUs: Long, elapsedUs: Long): PlaybackTick {
        val target = fromUs + elapsedUs
        return PlaybackTick(snap(target), finished = target >= endUs)
    }

    private fun nearestIndex(us: Long): Int {
        val found = frames.binarySearch(us)
        if (found >= 0) return found
        val next = -found - 1
        return when {
            next == 0 -> 0
            next > frames.lastIndex -> frames.lastIndex
            us - frames[next - 1] <= frames[next] - us -> next - 1
            else -> next
        }
    }

    private companion object {
        const val FALLBACK_FRAME_US = 33_333L
    }
}
