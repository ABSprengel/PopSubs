package io.github.absprengel.popsubs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CueTimelineTest {

    private val cues = listOf(
        SubtitleCue(0, 2000, "Intro"),
        SubtitleCue(3000, 6000, "SINGER: la la la"),
        SubtitleCue(4000, 5000, "BOB: Did you hear that?"),
    )

    private fun caption(t: Long, pre: Long = 0, post: Long = 0, limit: Long = 0) =
        CueTimeline(cues, pre, post, limit).captionAt(t)

    @Test
    fun `shows the active cue and nothing in a gap`() {
        assertEquals("Intro", caption(1000))
        assertEquals("", caption(2500))
    }

    @Test
    fun `shows every cue that overlaps the position, in file order`() {
        assertEquals("SINGER: la la la\nBOB: Did you hear that?", caption(4500))
        assertEquals("SINGER: la la la", caption(5500))
    }

    @Test
    fun `post-roll keeps the last cue up through a short gap`() {
        assertEquals("Intro", caption(2500, post = 700))
        assertEquals("", caption(2800, post = 700))
    }

    @Test
    fun `an active cue outranks a cue lingering in its post-roll`() {
        val back2back = listOf(SubtitleCue(0, 1000, "first"), SubtitleCue(1100, 1200, "short"))
        assertEquals("short", CueTimeline(back2back, 0, 700, 0).captionAt(1150))
    }

    @Test
    fun `pre-roll shows a cue before its start`() {
        assertEquals("SINGER: la la la", caption(2800, pre = 300))
    }

    // --- Overlap resolution ---

    private val handover = listOf(
        SubtitleCue(0, 2000, "aaaaaaaaaa"),            // 10 characters
        SubtitleCue(2000, 4000, "bbbbbbbbbbbbbbbbbbbb"), // 20 characters
    )

    @Test
    fun `without a limit, pre-roll stacks the next cue onto the current one`() {
        val t = CueTimeline(handover, 1000, 0, 0)
        assertEquals(listOf(0, 1), t.linesAt(1500))
    }

    @Test
    fun `an overlap within the limit is split so both cues read at the same speed`() {
        // Combined span 0..4000 split 10:20 → boundary at 1333, inside the contested 1000..2000.
        val t = CueTimeline(handover, 1000, 0, 1000)
        assertEquals(listOf(0), t.linesAt(1300))
        assertEquals(listOf(1), t.linesAt(1400))
        assertEquals(1, t.indexAt(1400))
    }

    @Test
    fun `equal reading load keeps the current cue to its end and the next waits`() {
        val even = listOf(SubtitleCue(0, 2000, "same"), SubtitleCue(2000, 4000, "same"))
        val t = CueTimeline(even, 1000, 0, 1000)
        assertEquals(listOf(0), t.linesAt(1999))
        assertEquals(listOf(1), t.linesAt(2000))
    }

    @Test
    fun `the split never leaves the contested interval`() {
        // A sloppy 100 ms file overlap: proportional split would land at 1500, clamped to 1900.
        val sloppy = listOf(SubtitleCue(0, 2000, "same"), SubtitleCue(1900, 3000, "same"))
        val t = CueTimeline(sloppy, 0, 0, 300)
        assertEquals(listOf(0), t.linesAt(1899))
        assertEquals(listOf(1), t.linesAt(1900))
    }

    @Test
    fun `an overlap longer than the limit stays stacked`() {
        val t = CueTimeline(handover, 1000, 0, 999)
        assertEquals(listOf(0, 1), t.linesAt(1500))
    }

    @Test
    fun `a cue lying inside another stays stacked whatever the limit`() {
        assertEquals("SINGER: la la la\nBOB: Did you hear that?", caption(4500, limit = 3000))
    }

    @Test
    fun `cues sharing a start stay stacked`() {
        val duet = listOf(SubtitleCue(0, 500, "left"), SubtitleCue(0, 800, "right"))
        assertEquals(listOf(0, 1), CueTimeline(duet, 0, 0, 3000).linesAt(100))
    }

    @Test
    fun `post-roll lingers from the resolved end, not the file end`() {
        val sloppy = listOf(SubtitleCue(0, 2000, "same"), SubtitleCue(1900, 2500, "same"))
        val t = CueTimeline(sloppy, 0, 700, 300)
        assertEquals(listOf(1), t.linesAt(2000)) // the first cue no longer stacks back in
        assertEquals(listOf(1), t.linesAt(3100))
    }

    @Test
    fun `every cue is shown at its own seek target`() {
        val longFirst = listOf(SubtitleCue(1000, 3000, "a much longer first line of text"), SubtitleCue(2900, 5000, "short"))
        val preRolledPast = listOf(SubtitleCue(1000, 1500, "a"), SubtitleCue(1200, 3000, "b".repeat(30)))
        val fixtures = listOf(
            // Longer text first: the split clamps to the first cue's end, after the second's start.
            longFirst to CueTimeline(longFirst, 0, 0, 300),
            // Pre-roll and a long second line put the boundary before the first cue's file start.
            preRolledPast to CueTimeline(preRolledPast, 1000, 0, 3000),
            handover to CueTimeline(handover, 1000, 0, 1000),
            cues to CueTimeline(cues, 300, 700, 3000),
        )
        for ((list, t) in fixtures) {
            for (i in list.indices) {
                val at = t.seekTargetMs(i)
                assertTrue("cue $i of $list not shown at $at", i in t.linesAt(at))
            }
        }
    }

    @Test
    fun `windows that share a start after clamping stay stacked`() {
        // Pre-roll clamps both windows to start at 0; splitting would leave the first one empty.
        val t = CueTimeline(listOf(SubtitleCue(300, 1500, "a"), SubtitleCue(800, 3000, "b".repeat(30))), 1000, 0, 3000)
        assertEquals(listOf(0, 1), t.linesAt(100))
    }

    @Test
    fun `reading length ignores whitespace`() {
        assertEquals(4, CueTimeline.readingLength(" ab\n c d "))
        assertEquals(1, CueTimeline.readingLength(""))
    }
}
