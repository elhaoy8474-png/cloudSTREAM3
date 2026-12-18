package com.kodastream.app.subtitles

/**
 * Reads an SRT or WebVTT file into cues without touching the timings.
 *
 * Anything it cannot read confidently comes back as null rather than as a
 * half-parsed file: a translation built on a guess would be worse than the
 * original subtitle.
 */
object SubtitleParser {

    private val timing = Regex(
        """^\s*((?:\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3})\s*-->\s*((?:\d{1,2}:)?\d{1,2}:\d{2}[.,]\d{1,3})(.*)$"""
    )

    fun parse(content: String): ParsedSubtitle? {
        if (content.isBlank()) return null
        val lineEnding = if (content.contains("\r\n")) "\r\n" else "\n"
        val lines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')

        var format = SubtitleFormat.SRT
        var start = 0
        val header = mutableListOf<String>()
        if (lines.firstOrNull()?.trim()?.startsWith("WEBVTT", ignoreCase = true) == true) {
            format = SubtitleFormat.VTT
            // Everything up to the first blank line is the WEBVTT header block.
            var i = 0
            while (i < lines.size && lines[i].isNotBlank()) {
                header += lines[i]
                i++
            }
            start = i
        }

        val cues = mutableListOf<SubtitleCue>()
        var i = start
        var index = 0
        while (i < lines.size) {
            if (lines[i].isBlank()) {
                i++
                continue
            }
            val blockStart = i
            // A block is: optional index, the timing line, then text until a blank line.
            var timingAt = i
            if (timing.matchEntire(lines[i]) == null) {
                if (lines[i].trim().toIntOrNull() == null) {
                    // NOTE/STYLE/REGION blocks in VTT, or text outside any cue: skip
                    // the whole block, it carries no cue.
                    while (i < lines.size && lines[i].isNotBlank()) i++
                    continue
                }
                timingAt = i + 1
            }
            val timingLine = lines.getOrNull(timingAt)
            val match = timingLine?.let { timing.matchEntire(it) }
                ?: return null // a cue with no readable timing line: refuse the file
            val startMs = parseTimestamp(match.groupValues[1]) ?: return null
            val endMs = parseTimestamp(match.groupValues[2]) ?: return null

            val textLines = mutableListOf<String>()
            var j = timingAt + 1
            while (j < lines.size && lines[j].isNotBlank()) {
                textLines += lines[j]
                j++
            }
            index++
            cues += SubtitleCue(
                index = index,
                startMs = startMs,
                endMs = endMs,
                timingLine = timingLine,
                text = textLines.joinToString("\n"),
            )
            i = j
            if (j == blockStart) i++ // never loop on a block that produced nothing
        }
        return if (cues.isEmpty()) null else ParsedSubtitle(format, cues, lineEnding, header)
    }

    /** "00:01:02,500" or "01:02.500" to milliseconds. */
    private fun parseTimestamp(value: String): Long? {
        val normalized = value.replace(',', '.')
        val parts = normalized.split(':')
        val secondsPart = parts.lastOrNull() ?: return null
        val seconds = secondsPart.toDoubleOrNull() ?: return null
        val minutes = parts.getOrNull(parts.size - 2)?.toLongOrNull() ?: 0L
        val hours = parts.getOrNull(parts.size - 3)?.toLongOrNull() ?: 0L
        return ((hours * 3600 + minutes * 60) * 1000 + (seconds * 1000).toLong())
    }
}
