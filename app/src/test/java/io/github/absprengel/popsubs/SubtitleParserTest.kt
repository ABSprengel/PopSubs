package io.github.absprengel.popsubs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Host-side tests for the VTT/SRT parsing that drives the whole app. These run on the JVM;
 * android.util.Log is stubbed out via `testOptions.unitTests.isReturnDefaultValues`.
 */
class SubtitleParserTest {

    private val bom = '﻿'

    private fun vtt(body: String) = SubtitleParser.parse(body, SubtitleParser.Format.VTT)
    private fun srt(body: String) = SubtitleParser.parse(body, SubtitleParser.Format.SRT)

    // --- WebVTT ---

    @Test
    fun `parses a basic vtt file`() {
        val result = vtt(
            """
            WEBVTT

            00:00:01.000 --> 00:00:02.500
            Hello

            00:00:03.000 --> 00:00:04.000
            World
            """.trimIndent()
        )
        assertNull(result.error)
        assertEquals(2, result.cues.size)
        assertEquals(SubtitleCue(1000, 2500, "Hello"), result.cues[0])
        assertEquals(SubtitleCue(3000, 4000, "World"), result.cues[1])
    }

    @Test
    fun `strips the bom before the webvtt header`() {
        val result = vtt("${bom}WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi\n")
        assertNull(result.error)
        assertEquals(1, result.cues.size)
    }

    @Test
    fun `reports a missing webvtt header`() {
        val result = vtt("00:00:01.000 --> 00:00:02.000\nNo header here\n")
        assertEquals(SubtitleParser.ParseError.BAD_VTT_HEADER, result.error)
        assertTrue(result.cues.isEmpty())
    }

    @Test
    fun `ignores note blocks and cue identifiers`() {
        val result = vtt(
            """
            WEBVTT

            NOTE this is a comment

            cue-identifier-1
            00:00:01.000 --> 00:00:02.000
            Text
            """.trimIndent()
        )
        assertEquals(1, result.cues.size)
        assertEquals("Text", result.cues[0].text)
    }

    @Test
    fun `ignores cue settings after the end timestamp`() {
        val result = vtt("WEBVTT\n\n00:00:01.000 --> 00:00:02.000 align:start position:10%\nText\n")
        assertEquals(1, result.cues.size)
        assertEquals(2000, result.cues[0].endTimeMs)
    }

    @Test
    fun `keeps multi-line cue text`() {
        val result = vtt("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nline one\nline two\n")
        assertEquals("line one\nline two", result.cues[0].text)
    }

    @Test
    fun `skips cues that end before they start`() {
        val result = vtt(
            """
            WEBVTT

            00:00:05.000 --> 00:00:02.000
            Backwards

            00:00:06.000 --> 00:00:07.000
            Fine
            """.trimIndent()
        )
        assertEquals(1, result.cues.size)
        assertEquals("Fine", result.cues[0].text)
    }

    @Test
    fun `sorts cues by start time`() {
        val result = vtt(
            """
            WEBVTT

            00:00:09.000 --> 00:00:10.000
            Later

            00:00:01.000 --> 00:00:02.000
            Earlier
            """.trimIndent()
        )
        assertEquals(listOf("Earlier", "Later"), result.cues.map { it.text })
    }

    // --- SubRip ---

    @Test
    fun `parses a basic srt file`() {
        val result = srt(
            """
            1
            00:00:01,000 --> 00:00:02,500
            Hello

            2
            00:00:03,000 --> 00:00:04,000
            World
            """.trimIndent()
        )
        assertNull(result.error)
        assertEquals(2, result.cues.size)
        assertEquals(SubtitleCue(1000, 2500, "Hello"), result.cues[0])
    }

    /** Regression: the BOM used to make the first index read as "﻿1", dropping cue 1 entirely. */
    @Test
    fun `keeps the first cue of a bom prefixed srt file`() {
        val result = srt(
            "${bom}1\n00:00:01,000 --> 00:00:02,000\nFirst\n\n" +
                "2\n00:00:03,000 --> 00:00:04,000\nSecond\n"
        )
        assertEquals(2, result.cues.size)
        assertEquals("First", result.cues[0].text)
    }

    @Test
    fun `handles crlf line endings`() {
        val result = srt("1\r\n00:00:01,000 --> 00:00:02,000\r\nHello\r\n\r\n")
        assertEquals(1, result.cues.size)
        assertEquals("Hello", result.cues[0].text)
    }

    @Test
    fun `accepts srt timestamps that use a dot separator`() {
        val result = srt("1\n00:00:01.000 --> 00:00:02.000\nHello\n")
        assertEquals(1, result.cues.size)
        assertEquals(1000, result.cues[0].startTimeMs)
    }

    @Test
    fun `skips srt cues with no text`() {
        val result = srt("1\n00:00:01,000 --> 00:00:02,000\n\n2\n00:00:03,000 --> 00:00:04,000\nText\n")
        assertEquals(1, result.cues.size)
        assertEquals("Text", result.cues[0].text)
    }

    // --- Timestamps ---

    @Test
    fun `parses hour minute second timestamps`() {
        assertEquals(3_723_004L, SubtitleParser.timeToMillis("01:02:03.004"))
    }

    @Test
    fun `parses minute second timestamps`() {
        assertEquals(62_500L, SubtitleParser.timeToMillis("01:02.500"))
    }

    @Test
    fun `pads and truncates fractional digits to milliseconds`() {
        assertEquals(1500L, SubtitleParser.timeToMillis("00:01.5"))
        assertEquals(1120L, SubtitleParser.timeToMillis("00:01.12"))
        assertEquals(1123L, SubtitleParser.timeToMillis("00:01.123456"))
    }

    @Test
    fun `treats a missing fraction as zero milliseconds`() {
        assertEquals(61_000L, SubtitleParser.timeToMillis("01:01"))
    }

    @Test
    fun `rejects malformed timestamps`() {
        assertNull(SubtitleParser.timeToMillis("00:60.000"))   // seconds out of range
        assertNull(SubtitleParser.timeToMillis("61:00.000"))   // minutes out of range
        assertNull(SubtitleParser.timeToMillis("00:61:00.000")) // minutes out of range
        assertNull(SubtitleParser.timeToMillis("0:0:0:0.000")) // too many parts
        assertNull(SubtitleParser.timeToMillis("12.000"))      // no colon
        assertNull(SubtitleParser.timeToMillis("aa:bb.ccc"))   // not numeric
        assertNull(SubtitleParser.timeToMillis(""))
    }

    // --- Format detection ---

    @Test
    fun `detects format from the file name`() {
        assertEquals(SubtitleParser.Format.VTT, SubtitleParser.formatForFileName("Movie.VTT"))
        assertEquals(SubtitleParser.Format.SRT, SubtitleParser.formatForFileName("movie.srt"))
        assertNull(SubtitleParser.formatForFileName("movie.txt"))
    }

    @Test
    fun `detects format from the mime type`() {
        assertEquals(SubtitleParser.Format.VTT, SubtitleParser.formatForMimeType("text/vtt"))
        assertEquals(SubtitleParser.Format.SRT, SubtitleParser.formatForMimeType("application/x-subrip"))
        assertNull(SubtitleParser.formatForMimeType("text/plain"))
        assertNull(SubtitleParser.formatForMimeType(null))
    }

    @Test
    fun `detects format from the file content`() {
        assertEquals(SubtitleParser.Format.VTT, SubtitleParser.detectFormat("${bom}WEBVTT\n\n"))
        assertEquals(
            SubtitleParser.Format.SRT,
            SubtitleParser.detectFormat("1\n00:00:01,000 --> 00:00:02,000\nHi\n")
        )
        assertEquals(
            SubtitleParser.Format.VTT,
            SubtitleParser.detectFormat("00:00:01.000 --> 00:00:02.000\nHi\n")
        )
        // An SRT that uses dots is still SRT — the leading index line gives it away.
        assertEquals(
            SubtitleParser.Format.SRT,
            SubtitleParser.detectFormat("1\n00:00:01.000 --> 00:00:02.000\nHi\n")
        )
        assertNull(SubtitleParser.detectFormat("just some prose\nwith no timings\n"))
    }

    // --- Reading ---

    @Test
    fun `reads input up to the size limit`() {
        val text = SubtitleParser.readText("WEBVTT\n".byteInputStream(), maxBytes = 7)
        assertEquals("WEBVTT\n", text)
    }

    @Test
    fun `refuses input over the size limit instead of reading it whole`() {
        try {
            SubtitleParser.readText("WEBVTT\n!".byteInputStream(), maxBytes = 7)
            fail("expected FileTooLargeException")
        } catch (e: SubtitleParser.FileTooLargeException) {
            assertEquals(7, e.limitBytes)
        }
    }

    @Test
    fun `the default limit stops a stream far larger than any subtitle file`() {
        // Endless stream: without the cap this would read until the heap ran out.
        val endless = object : java.io.InputStream() {
            override fun read(): Int = 'x'.code
            override fun read(b: ByteArray, off: Int, len: Int): Int { b.fill('x'.code.toByte(), off, off + len); return len }
        }
        try {
            SubtitleParser.readText(endless)
            fail("expected FileTooLargeException")
        } catch (e: SubtitleParser.FileTooLargeException) {
            assertEquals(SubtitleParser.MAX_FILE_BYTES, e.limitBytes)
        }
    }

    // --- Markup ---

    @Test
    fun `strips vtt voice, class and style tags and decodes entities`() {
        val result = vtt(
            "WEBVTT\n\n00:00.000 --> 00:01.000\n" +
                "<v Bob>Fish &amp; chips? <i>Really</i>, <c.yellow>Bob</c>?</v>\n"
        )
        assertEquals("Fish & chips? Really, Bob?", result.cues.single().text)
    }

    @Test
    fun `strips vtt inline timestamps and keeps escaped angle brackets`() {
        val result = vtt(
            "WEBVTT\n\n00:00.000 --> 00:02.000\n" +
                "One <00:00:01.000>two &lt;3&gt; &nbsp;x\n"
        )
        assertEquals("One two <3> \u00A0x", result.cues.single().text)
    }

    @Test
    fun `keeps a bare less-than sign that is not a tag`() {
        val result = srt("1\n00:00:00,000 --> 00:00:01,000\nx < y and y > z\n")
        assertEquals("x < y and y > z", result.cues.single().text)
    }

    @Test
    fun `strips srt html tags and ass override blocks`() {
        val result = srt(
            "1\n00:00:00,000 --> 00:00:01,000\n" +
                "{\\an8}<i>Upstairs</i> <font color=\"#ffff00\">now</font>\n<b>Go</b>\n"
        )
        assertEquals("Upstairs now\nGo", result.cues.single().text)
    }

    @Test
    fun `drops a cue whose text is only markup`() {
        val result = srt(
            "1\n00:00:00,000 --> 00:00:01,000\n{\\an8}<i></i>\n\n" +
                "2\n00:00:02,000 --> 00:00:03,000\nReal\n"
        )
        assertEquals(listOf("Real"), result.cues.map { it.text })
    }

    // --- Encodings ---

    private val srtSample = "1\n00:00:01,000 --> 00:00:02,000\nCafé, naïve, ½ — déjà vu\n"

    private fun readSrt(bytes: ByteArray) =
        srt(SubtitleParser.readText(bytes.inputStream())).cues.map { it.text }

    @Test
    fun `reads utf-8 without a bom`() {
        assertEquals(listOf("Café, naïve, ½ — déjà vu"), readSrt(srtSample.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `reads utf-16 little endian with a bom`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + srtSample.toByteArray(Charsets.UTF_16LE)
        assertEquals(listOf("Café, naïve, ½ — déjà vu"), readSrt(bytes))
    }

    @Test
    fun `reads utf-16 big endian with a bom`() {
        val bytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + srtSample.toByteArray(Charsets.UTF_16BE)
        assertEquals(listOf("Café, naïve, ½ — déjà vu"), readSrt(bytes))
    }

    @Test
    fun `falls back to windows-1252 when the bytes are not valid utf-8`() {
        val bytes = srtSample.toByteArray(charset("windows-1252"))
        assertEquals(listOf("Café, naïve, ½ — déjà vu"), readSrt(bytes))
    }
}

