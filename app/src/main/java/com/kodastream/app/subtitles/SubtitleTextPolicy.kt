package com.kodastream.app.subtitles

/**
 * What in a subtitle is worth translating.
 *
 * A cue that is only music, only symbols or only a sound-effect marker has no
 * words to translate, and running it through a translator would replace it
 * with something invented. Those pass through exactly as they were.
 */
object SubtitleTextPolicy {

    private val inlineTag = Regex("<[^>]*>")
    private val assOverride = Regex("\\{[^}]*}")
    private val musicNote = Regex("[\u2669\u266A\u266B\u266C\u266D\u266E\u266F]")
    private val htmlEntity = Regex("&[a-zA-Z#0-9]+;")

    /** True when this line has words a translator can work on. */
    fun isTranslatable(line: String): Boolean {
        val visible = line
            .replace(inlineTag, "")
            .replace(assOverride, "")
            .replace(htmlEntity, "")
            .replace(musicNote, "")
            .trim()
        if (visible.isEmpty()) return false
        return visible.any { it.isLetter() }
    }

    /** True when any line of the cue has words. */
    fun isTranslatable(cue: SubtitleCue): Boolean =
        cue.text.split("\n").any { isTranslatable(it) }
}
