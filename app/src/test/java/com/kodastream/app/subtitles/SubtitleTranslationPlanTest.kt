package com.kodastream.app.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleTranslationPlanTest {

    private fun cue(index: Int, text: String) = SubtitleCue(
        index = index,
        startMs = index * 1000L,
        endMs = index * 1000L + 900,
        timingLine = "00:00:0$index,000 --> 00:00:0$index,900",
        text = text,
    )

    @Test
    fun `music and symbol only lines are left alone`() {
        assertFalse(SubtitleTextPolicy.isTranslatable("\u266A \u266A \u266A"))
        assertFalse(SubtitleTextPolicy.isTranslatable("<i>\u266B</i>"))
        assertFalse(SubtitleTextPolicy.isTranslatable("   "))
        assertFalse(SubtitleTextPolicy.isTranslatable("{\\an8}"))
        assertFalse(SubtitleTextPolicy.isTranslatable("... !!"))
        assertTrue(SubtitleTextPolicy.isTranslatable("Hello"))
        assertTrue(SubtitleTextPolicy.isTranslatable("<i>안녕</i>"))
    }

    @Test
    fun `only cues with words are queued for translation`() {
        val parsed = ParsedSubtitle(
            format = SubtitleFormat.SRT,
            lineEnding = "\n",
            cues = listOf(cue(1, "Hello"), cue(2, "\u266A \u266A"), cue(3, "Bye")),
        )
        assertEquals(listOf(1, 3), SubtitleTranslationPlan.pending(parsed).map { it.index })
    }

    @Test
    fun `a two line cue keeps its line count and its untranslated line`() {
        val parsed = ParsedSubtitle(
            format = SubtitleFormat.SRT,
            lineEnding = "\n",
            cues = listOf(cue(1, "Hello\n\u266A \u266A")),
        )
        val applied = SubtitleTranslationPlan.apply(parsed, mapOf(1 to listOf("مرحبا")))
        assertEquals("مرحبا\n\u266A \u266A", applied[1])
    }

    @Test
    fun `a cue with no translation keeps its original text`() {
        val parsed = ParsedSubtitle(
            format = SubtitleFormat.SRT,
            lineEnding = "\n",
            cues = listOf(cue(1, "Hello")),
        )
        assertEquals("Hello", SubtitleTranslationPlan.apply(parsed, emptyMap())[1])
    }

    @Test
    fun `the cache key is stable and per language`() {
        val a = SubtitleCacheKey.key("https://x/sub.srt|en", "ar")
        val b = SubtitleCacheKey.key("https://x/sub.srt|en", "ar")
        val other = SubtitleCacheKey.key("https://x/sub.srt|en", "fr")
        val otherSource = SubtitleCacheKey.key("https://x/sub2.srt|en", "ar")
        assertEquals(a, b)
        assertTrue(a != other)
        assertTrue(a != otherSource)
        assertEquals(32, a.length)
    }
}
