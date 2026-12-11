package io.github.absprengel.popsubs

import kotlin.math.roundToLong

/**
 * Which cues are on screen at a playback position. Pure, so it is unit tested on the JVM.
 *
 * Built once per loaded file and per change of the timing settings, never per tick: the overlap
 * pass below compares cue pairs, and [indexAt] and [linesAt] both read the windows it leaves, so
 * cue skipping and the caption cannot disagree about what is showing.
 *
 * [cues] must be sorted by start time, which is how [SubtitleParser] returns them.
 */
class CueTimeline(
    private val cues: List<SubtitleCue>,
    preRollMs: Long,
    private val postRollMs: Long,
    overlapLimitMs: Long,
) {
    /**
     * When each cue is shown, after pre-roll and overlap resolution; end is exclusive. Playback
     * starts at 0, so pre-roll never reaches below it: time before 0 is never on screen, and
     * counting it would skew the reading-speed split in favour of the first cue's neighbour.
     */
    private val shownFrom = LongArray(cues.size) { (cues[it].startTimeMs - preRollMs).coerceAtLeast(0) }
    private val shownUntil = LongArray(cues.size) { cues[it].endTimeMs }

    init {
        resolveOverlaps(overlapLimitMs)
    }

    /**
     * Two cues that overlap for at most [limitMs] are handed over instead of stacked, whether the
     * overlap comes from the file's own timing or from pre-roll. The contested time is split so
     * both cues are read at the same characters per second: the boundary divides the pair's
     * combined span in proportion to their text lengths, clamped to the contested interval.
     *
     * Overlaps longer than the limit stay stacked, as do cues sharing a start and a cue lying
     * wholly inside another: those are simultaneous captions, not sloppy timing. A cue gets one
     * window, so splitting the outer cue of a containment would lose its tail.
     *
     * Both window comparisons are strict, and both read the windows as already adjusted, so the
     * boundary always falls strictly inside each window and no cue is left with an empty one.
     * Two windows can share a start even when the files' starts differ, once pre-roll is clamped
     * at 0.
     */
    private fun resolveOverlaps(limitMs: Long) {
        if (limitMs <= 0) return
        for (b in cues.indices) {
            for (a in 0 until b) {
                if (cues[a].startTimeMs >= cues[b].startTimeMs) continue
                if (shownFrom[b] <= shownFrom[a]) continue
                val contestedFrom = maxOf(shownFrom[a], shownFrom[b])
                val contestedUntil = shownUntil[a]
                if (contestedUntil <= contestedFrom) continue
                if (shownUntil[b] <= shownUntil[a]) continue
                if (contestedUntil - contestedFrom > limitMs) continue
                val lenA = readingLength(cues[a].text).toDouble()
                val lenB = readingLength(cues[b].text).toDouble()
                val boundary = ((lenA * shownUntil[b] + lenB * shownFrom[a]) / (lenA + lenB))
                    .roundToLong()
                    .coerceIn(contestedFrom, contestedUntil)
                shownUntil[a] = boundary
                shownFrom[b] = maxOf(shownFrom[b], boundary)
            }
        }
    }

    /**
     * Where to seek to show cue [i]: its file start, moved into its shown window. A hand-over can
     * start the window after the file start, or (with pre-roll) end it before; seeking to the bare
     * file start would then show the neighbour, and cue skipping would step over this cue.
     */
    fun seekTargetMs(i: Int): Long = cues[i].startTimeMs.coerceIn(shownFrom[i], shownUntil[i] - 1)

    private fun shownAt(i: Int, t: Long) = t >= shownFrom[i] && t < shownUntil[i]

    /**
     * Index of the first cue shown at [t], or -1 if none.
     *
     * A shown cue always wins. Post-roll only fills the silence *after* a cue, and is checked
     * second: folding it into one pass would let a cue lingering in its post-roll outrank the next
     * cue that has already started, hiding it until the linger expired — and hiding a short cue
     * completely.
     */
    fun indexAt(t: Long): Int {
        val shown = cues.indices.firstOrNull { shownAt(it, t) }
        if (shown != null) return shown
        // Nothing shown: keep the most recent cue up for its post-roll, so the overlay does not
        // flicker off and on across short gaps.
        return cues.indices.lastOrNull { t >= shownUntil[it] && t < shownUntil[it] + postRollMs } ?: -1
    }

    /**
     * Indices of every cue on screen at [t], in file order. Overlapping cues (two speakers, lyrics
     * over dialogue) are all shown, one line each; showing only [indexAt]'s cue hid the later one
     * for as long as the earlier one lasted.
     */
    fun linesAt(t: Long): List<Int> {
        val shown = cues.indices.filter { shownAt(it, t) }
        if (shown.isNotEmpty()) return shown
        val lingering = indexAt(t)
        return if (lingering >= 0) listOf(lingering) else emptyList()
    }

    /** The caption at [t] as one string, a line per cue, or "" for none. */
    fun captionAt(t: Long): String = linesAt(t).joinToString("\n") { cues[it].text }

    companion object {
        val EMPTY = CueTimeline(emptyList(), 0, 0, 0)

        /** Characters a reader has to take in; whitespace and line breaks do not count. */
        fun readingLength(text: String): Int = text.count { !it.isWhitespace() }.coerceAtLeast(1)
    }
}
