package io.github.absprengel.popsubs

import org.junit.Assert.assertEquals
import org.junit.Test

class CueTimelineTest {

    private val cues = listOf(
        SubtitleCue(0, 2000, "Intro"),
        SubtitleCue(3000, 6000, "SINGER: la la la"),
        SubtitleCue(4000, 5000, "BOB: Did you hear that?"),
    )

    private fun caption(t: Long, pre: Long = 0, post: Long = 0) = CueTimeline.captionAt(cues, t, pre, post)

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
        assertEquals("short", CueTimeline.captionAt(back2back, 1150, 0, 700))
    }

    @Test
    fun `pre-roll shows a cue before its start`() {
        assertEquals("SINGER: la la la", caption(2800, pre = 300))
    }
}
