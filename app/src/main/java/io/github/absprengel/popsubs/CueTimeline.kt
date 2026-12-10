package io.github.absprengel.popsubs

/**
 * Which cue, and which caption text, belong to a playback position. Pure, so it is unit tested on
 * the JVM; [MainActivity] supplies the cues and the pre-/post-roll settings.
 */
object CueTimeline {

    /**
     * Index of the cue active at [t] once padding is applied, or -1 if none.
     *
     * A genuinely active cue always wins. Post-roll only fills the silence *after* a cue, and is
     * checked second: folding it into one pass would let a cue lingering in its post-roll outrank
     * the next cue that has already started, hiding it until the linger expired — and hiding a
     * short cue completely.
     */
    fun indexAt(cues: List<SubtitleCue>, t: Long, preRollMs: Long, postRollMs: Long): Int {
        val active = cues.indexOfFirst { c -> t >= c.startTimeMs - preRollMs && t < c.endTimeMs }
        if (active >= 0) return active
        // Nothing active: keep the most recent cue up for its post-roll, so the overlay does not
        // flicker off and on across short gaps.
        return cues.indexOfLast { c -> t >= c.endTimeMs && t < c.endTimeMs + postRollMs }
    }

    /**
     * The caption to show at [t], or "" for none. Overlapping cues (two speakers, lyrics over
     * dialogue) are all shown, one per line in file order; showing only [indexAt]'s cue hid the
     * later one for as long as the earlier one lasted.
     */
    fun captionAt(cues: List<SubtitleCue>, t: Long, preRollMs: Long, postRollMs: Long): String {
        val active = cues.filter { c -> t >= c.startTimeMs - preRollMs && t < c.endTimeMs }
        if (active.isNotEmpty()) return active.joinToString("\n") { it.text }
        return cues.getOrNull(indexAt(cues, t, preRollMs, postRollMs))?.text ?: ""
    }
}
