package io.github.absprengel.popsubs

import android.util.Log
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** One timed subtitle block. Times are media-time milliseconds. */
data class SubtitleCue(val startTimeMs: Long, val endTimeMs: Long, val text: String)

/**
 * WebVTT / SubRip parsing, kept free of any Android UI dependency so it can be unit tested on the
 * JVM. Failures are reported via [Result.error] for the caller to surface; the parsers themselves
 * are permissive and skip malformed cues rather than aborting.
 */
object SubtitleParser {

    private const val TAG = "SubtitleParser"

    /** UTF-8 byte order mark. BufferedReader does not strip it, so both parsers must. */
    private const val BOM = '\uFEFF'

    enum class Format { VTT, SRT }

    enum class ParseError {
        /** File did not start with the mandatory WEBVTT signature. */
        BAD_VTT_HEADER,

        /** An exception escaped mid-parse; [Result.cues] holds whatever was read before it. */
        FAILED
    }

    data class Result(val cues: List<SubtitleCue>, val error: ParseError? = null)

    fun parse(text: String, format: Format): Result = when (format) {
        Format.VTT -> parseVtt(text.reader().buffered())
        Format.SRT -> parseSrt(text.reader().buffered())
    }

    /**
     * Largest file [readText] accepts. Real subtitle files are well under 1 MB; without a cap,
     * opening a video through the catch-all MIME filter read it whole and ran the heap out of memory.
     */
    const val MAX_FILE_BYTES = 10 * 1024 * 1024

    /** Thrown by [readText] for input longer than its limit. */
    class FileTooLargeException(val limitBytes: Int) :
        IOException("Input exceeds $limitBytes bytes")

    /** Reads [input] whole, refusing anything longer than [maxBytes] before it is decoded. */
    fun readText(input: InputStream, maxBytes: Int = MAX_FILE_BYTES): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        input.use {
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                if (out.size() + n > maxBytes) throw FileTooLargeException(maxBytes)
                out.write(buffer, 0, n)
            }
        }
        return decodeText(out.toByteArray())
    }

    /**
     * A UTF-16 byte order mark selects UTF-16 (Windows tools write it when saving as "Unicode").
     * Otherwise strict UTF-8; bytes that are not valid UTF-8 are read as Windows-1252, the usual
     * encoding of older Western-European SRT files, instead of becoming U+FFFD replacement chars.
     * A UTF-8 BOM is kept here and stripped by the parsers.
     */
    internal fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            Log.w(TAG, "Not valid UTF-8, reading as windows-1252")
            String(bytes, Charset.forName("windows-1252"))
        }
    }

    /** Resolve a format from a file name, or null if the extension is not one we handle. */
    fun formatForFileName(fileName: String): Format? = when {
        fileName.endsWith(".vtt", ignoreCase = true) -> Format.VTT
        fileName.endsWith(".srt", ignoreCase = true) -> Format.SRT
        else -> null
    }

    /** Resolve a format from a content-provider MIME type, or null if it is not conclusive. */
    fun formatForMimeType(mimeType: String?): Format? = when (mimeType?.lowercase()) {
        "text/vtt", "text/webvtt" -> Format.VTT
        "application/x-subrip", "application/x-srt", "text/srt" -> Format.SRT
        else -> null
    }

    /**
     * Last-resort format detection from the file's own content, for providers that report a
     * generic MIME type and a name without a usable extension.
     */
    fun detectFormat(text: String): Format? {
        val body = text.removePrefix(BOM.toString())
        if (body.trimStart().startsWith("WEBVTT")) return Format.VTT
        val lines = body.lineSequence().filter { it.isNotBlank() }.toList()
        val timingIndex = lines.indexOfFirst { it.contains("-->") }
        if (timingIndex < 0) return null
        // SRT precedes its timecode with a numeric index line and normally uses a comma as the
        // decimal separator; either signal alone is enough, since parseSrt tolerates dots too.
        val hasIndexLine = timingIndex > 0 && lines[timingIndex - 1].trim().toIntOrNull() != null
        val usesComma = lines[timingIndex].substringBefore("-->").contains(',')
        return if (hasIndexLine || usesComma) Format.SRT else Format.VTT
    }

    // --- WebVTT ---

    private fun parseVtt(reader: BufferedReader): Result {
        val cues = mutableListOf<SubtitleCue>()
        try {
            val header = reader.readLine()?.removePrefix(BOM.toString())
            if (header == null || !header.trim().startsWith("WEBVTT")) {
                Log.e(TAG, "Bad VTT header: '$header'")
                return Result(emptyList(), ParseError.BAD_VTT_HEADER)
            }
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line?.trim() ?: ""
                // Blank separators, comment blocks and cue identifiers carry no timing.
                if (trimmed.isEmpty() || trimmed.startsWith("NOTE")) continue
                if (trimmed.contains("-->")) {
                    parseVttCue(trimmed, reader, cues)
                } else {
                    Log.w(TAG, "Skipping non-timing VTT line: $trimmed")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Parse VTT error", e)
            return Result(cues.sortedBy { it.startTimeMs }, ParseError.FAILED)
        } finally {
            runCatching { reader.close() }
        }
        return Result(cues.sortedBy { it.startTimeMs })
    }

    private fun parseVttCue(timingLine: String, reader: BufferedReader, cues: MutableList<SubtitleCue>) {
        try {
            val parts = timingLine.split("-->")
            if (parts.size < 2) {
                Log.w(TAG, "Bad VTT timing line: $timingLine")
                return
            }
            val start = timeToMillis(parts[0].trim())
            // The end timestamp may be followed by cue settings (e.g. "align:start").
            val end = timeToMillis(parts[1].trim().split(Regex("\\s+"))[0])
            val text = cleanVttText(readTextBlock(reader))
            when {
                start == null || end == null || text.isEmpty() -> Log.w(TAG, "Bad VTT cue: $timingLine")
                end <= start -> Log.w(TAG, "VTT end <= start: $timingLine")
                else -> cues.add(SubtitleCue(start, end, text))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Parse VTT cue error: $timingLine", e)
        }
    }

    // --- SubRip ---

    private fun parseSrt(reader: BufferedReader): Result {
        val cues = mutableListOf<SubtitleCue>()
        try {
            var line: String?
            var isFirstLine = true
            while (reader.readLine().also { line = it } != null) {
                var trimmed = line?.trim()
                if (isFirstLine) {
                    // Strip the BOM, otherwise the leading index reads as "\uFEFF1" and the whole
                    // first cue is silently dropped.
                    trimmed = trimmed?.removePrefix(BOM.toString())
                    isFirstLine = false
                }
                if (trimmed.isNullOrEmpty()) continue
                // Cues begin with a numeric index line.
                if (trimmed.toIntOrNull() == null) continue

                val timingLine = reader.readLine()?.trim()
                if (timingLine == null || !timingLine.contains("-->")) continue
                val parts = timingLine.split("-->")
                if (parts.size < 2) continue

                // SRT uses a comma as the decimal separator.
                val start = timeToMillis(parts[0].trim().replace(',', '.'))
                val end = timeToMillis(parts[1].trim().split(Regex("\\s+"))[0].replace(',', '.'))
                val text = cleanSrtText(readTextBlock(reader))
                if (start != null && end != null && text.isNotEmpty() && end > start) {
                    cues.add(SubtitleCue(start, end, text))
                } else {
                    Log.w(TAG, "Skipping invalid SRT cue: $trimmed / $timingLine")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Parse SRT error", e)
            return Result(cues.sortedBy { it.startTimeMs }, ParseError.FAILED)
        } finally {
            runCatching { reader.close() }
        }
        return Result(cues.sortedBy { it.startTimeMs })
    }

    /** Consume lines up to the next blank line (or EOF) as a cue's payload text. */
    private fun readTextBlock(reader: BufferedReader): String {
        val text = StringBuilder()
        var line: String? = reader.readLine()
        while (line != null && line.isNotBlank()) {
            if (text.isNotEmpty()) text.append("\n")
            text.append(line)
            line = reader.readLine()
        }
        return text.toString()
    }

    // --- Cue markup ---
    //
    // Captions are shown as plain text, so markup is stripped rather than rendered. A tag must
    // start with a letter or '/' after '<', so a bare "x < y" in dialogue is left alone.

    private val tagRegex = Regex("</?[A-Za-z][^<>]*>")
    private val vttTimestampTagRegex = Regex("<\\d{1,2}(:\\d{2}){1,2}\\.\\d{3}>")
    private val assOverrideRegex = Regex("\\{\\\\[^}]*\\}")
    private val numericEntityRegex = Regex("&#(x[0-9A-Fa-f]+|\\d+);")
    private val namedEntities = mapOf(
        "&lt;" to "<", "&gt;" to ">", "&nbsp;" to "\u00A0", "&lrm;" to "\u200E",
        "&rlm;" to "\u200F", "&quot;" to "\"", "&apos;" to "'"
    )

    /** WebVTT: drop voice/class/style tags and inline timestamps, then decode character references. */
    internal fun cleanVttText(text: String): String {
        var out = text.replace(vttTimestampTagRegex, "").replace(tagRegex, "")
        out = numericEntityRegex.replace(out) { m ->
            val v = m.groupValues[1]
            val code = if (v.startsWith("x")) v.drop(1).toIntOrNull(16) else v.toIntOrNull()
            if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
        }
        for ((entity, char) in namedEntities) out = out.replace(entity, char)
        // &amp; last, so "&amp;lt;" becomes the literal "&lt;" rather than "<".
        return out.replace("&amp;", "&").trim()
    }

    /** SubRip: drop HTML-style tags and ASS override blocks such as `{\an8}`. */
    internal fun cleanSrtText(text: String): String =
        text.replace(assOverrideRegex, "").replace(tagRegex, "").trim()

    // --- Timestamps ---

    /**
     * Parse `HH:MM:SS.mmm` or `MM:SS.mmm` into milliseconds, or null if malformed.
     * Fractional digits are padded/truncated to three; minutes and seconds must be 0-59.
     */
    fun timeToMillis(timestamp: String): Long? {
        try {
            val parts = timestamp.split(":")
            val last = parts.last()
            val dot = last.indexOf('.')
            val secondsPart = if (dot != -1) last.substring(0, dot) else last
            val fractionPart = if (dot != -1) last.substring(dot + 1) else "0"

            val fractionDigits = fractionPart.filter { it.isDigit() }
            if (fractionDigits.isEmpty()) {
                Log.w(TAG, "Bad milliseconds: $timestamp")
                return null
            }
            val millis = fractionDigits.padEnd(3, '0').take(3).toLong()

            if (!secondsPart.isPositiveInteger()) {
                Log.w(TAG, "Bad seconds: $timestamp")
                return null
            }
            val seconds = secondsPart.toLong()
            if (seconds > 59) {
                Log.w(TAG, "Seconds out of range: $timestamp")
                return null
            }

            return when (parts.size) {
                3 -> {
                    if (!parts[0].isPositiveInteger() || !parts[1].isPositiveInteger()) {
                        Log.w(TAG, "Bad hours/minutes: $timestamp")
                        return null
                    }
                    val minutes = parts[1].toLong()
                    if (minutes > 59) {
                        Log.w(TAG, "Minutes out of range: $timestamp")
                        return null
                    }
                    parts[0].toLong() * 3_600_000 + minutes * 60_000 + seconds * 1000 + millis
                }
                2 -> {
                    if (!parts[0].isPositiveInteger()) {
                        Log.w(TAG, "Bad minutes: $timestamp")
                        return null
                    }
                    val minutes = parts[0].toLong()
                    if (minutes > 59) {
                        Log.w(TAG, "Minutes out of range: $timestamp")
                        return null
                    }
                    minutes * 60_000 + seconds * 1000 + millis
                }
                else -> {
                    Log.w(TAG, "Unexpected colon count: $timestamp")
                    null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Timestamp parse error: $timestamp", e)
            return null
        }
    }

    private fun String.isPositiveInteger(): Boolean = isNotEmpty() && all { it.isDigit() }
}
