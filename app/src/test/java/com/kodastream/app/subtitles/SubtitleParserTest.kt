package com.kodastream.app.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleParserTest {

    private val srt = """
        1
        00:00:01,500 --> 00:00:03,000
        Hello there

        2
        00:00:04,250 --> 00:00:06,000
        <i>Two lines</i>
        and a second one

        3
        00:00:07,000 --> 00:00:08,000
        Bye

    """.trimIndent()

    @Test
    fun `parses every cue and keeps the timing lines exactly`() {
        val parsed = SubtitleParser.parse(srt)!!
        assertEquals(3, parsed.cues.size)
        assertEquals("00:00:01,500 --> 00:00:03,000", parsed.cues[0].timingLine)
        assertEquals(1500L, parsed.cues[0].startMs)
        assertEquals(3000L, parsed.cues[0].endMs)
        assertEquals("Hello there", parsed.cues[0].text)
        assertEquals("<i>Two lines</i>\nand a second one", parsed.cues[1].text)
    }

    @Test
    fun `writing an untranslated file gives the same cues and timings back`() {
        val parsed = SubtitleParser.parse(srt)!!
        val written = SubtitleWriter.write(parsed, emptyMap())
        val reparsed = SubtitleParser.parse(written)!!
        assertEquals(parsed.cues.size, reparsed.cues.size)
        parsed.cues.zip(reparsed.cues).forEach { (a, b) ->
            assertEquals(a.timingLine, b.timingLine)
            assertEquals(a.startMs, b.startMs)
            assertEquals(a.endMs, b.endMs)
            assertEquals(a.text, b.text)
        }
    }

    @Test
    fun `webvtt keeps its header and cue settings and skips notes`() {
        val vtt = """
            WEBVTT
            Kind: captions

            NOTE this is a comment

            00:00:01.000 --> 00:00:02.500 align:start position:10%
            Hello

            00:00:03.000 --> 00:00:04.000
            World
        """.trimIndent()
        val parsed = SubtitleParser.parse(vtt)!!
        assertEquals(SubtitleFormat.VTT, parsed.format)
        assertEquals(2, parsed.cues.size)
        assertTrue(parsed.cues[0].timingLine.endsWith("align:start position:10%"))
        assertEquals("Hello", parsed.cues[0].text)

        val written = SubtitleWriter.write(parsed, mapOf(1 to "مرحبا"))
        assertTrue(written.startsWith("WEBVTT"))
        assertTrue(written.contains("00:00:01.000 --> 00:00:02.500 align:start position:10%"))
        assertTrue(written.contains("مرحبا"))
    }

    @Test
    fun `a file whose cue has no readable timing is refused`() {
        assertNull(SubtitleParser.parse("1\nnot a timestamp\nHello"))
        assertNull(SubtitleParser.parse(""))
        assertNull(SubtitleParser.parse("   "))
    }

    @Test
    fun `timestamps with hours and short fractions parse`() {
        val text = "1\n01:02:03,004 --> 01:02:04,5\nLong episode"
        val parsed = SubtitleParser.parse(text)!!
        assertEquals(3723004L, parsed.cues[0].startMs)
        assertEquals(3724500L, parsed.cues[0].endMs)
    }

    @Test
    fun `windows line endings survive a round trip`() {
        val crlf = "1\r\n00:00:01,000 --> 00:00:02,000\r\nHello\r\n\r\n"
        val parsed = SubtitleParser.parse(crlf)!!
        assertEquals("\r\n", parsed.lineEnding)
        assertTrue(SubtitleWriter.write(parsed, emptyMap()).contains("\r\n"))
    }
}
