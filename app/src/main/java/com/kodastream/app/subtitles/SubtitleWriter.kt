package com.kodastream.app.subtitles

/**
 * Writes cues back out in the same format they came in.
 *
 * The timing line is copied verbatim, so a translated file differs from the
 * original only in the words: same cues, same order, same times, same count.
 */
object SubtitleWriter {

    fun write(parsed: ParsedSubtitle, translated: Map<Int, String>): String {
        val newline = parsed.lineEnding
        val out = StringBuilder()
        if (parsed.format == SubtitleFormat.VTT) {
            if (parsed.header.isNotEmpty()) {
                parsed.header.forEach { out.append(it).append(newline) }
                out.append(newline)
            } else {
                out.append("WEBVTT").append(newline).append(newline)
            }
        }
        parsed.cues.forEach { cue ->
            if (parsed.format == SubtitleFormat.SRT) {
                out.append(cue.index).append(newline)
            }
            out.append(cue.timingLine).append(newline)
            val text = translated[cue.index] ?: cue.text
            if (text.isNotEmpty()) {
                text.split("\n").forEach { line -> out.append(line).append(newline) }
            }
            out.append(newline)
        }
        return out.toString()
    }
}
