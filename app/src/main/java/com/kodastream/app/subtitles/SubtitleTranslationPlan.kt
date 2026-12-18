package com.kodastream.app.subtitles

/**
 * Turns a parsed subtitle into the work a translator has to do, and puts the
 * answers back without touching anything else.
 *
 * Only lines with words are translated; every other line, and every cue that
 * has no words at all, keeps its original text.
 */
object SubtitleTranslationPlan {

    /** The cues that carry words, in file order. */
    fun pending(parsed: ParsedSubtitle): List<SubtitleCue> =
        parsed.cues.filter { SubtitleTextPolicy.isTranslatable(it) }

    /**
     * @param translatedLines cue index to its translated lines, in the same
     *   order and count as the original lines that had words. Missing entries
     *   keep the original text, so a failed batch leaves a usable file.
     */
    fun apply(parsed: ParsedSubtitle, translatedLines: Map<Int, List<String>>): Map<Int, String> {
        val result = LinkedHashMap<Int, String>(parsed.cues.size)
        parsed.cues.forEach { cue ->
            val originalLines = cue.text.split("\n")
            val translated = translatedLines[cue.index]
            if (translated == null) {
                result[cue.index] = cue.text
                return@forEach
            }
            var next = 0
            val rebuilt = originalLines.map { line ->
                if (!SubtitleTextPolicy.isTranslatable(line)) {
                    line
                } else {
                    translated.getOrNull(next++) ?: line
                }
            }
            result[cue.index] = rebuilt.joinToString("\n")
        }
        return result
    }
}
