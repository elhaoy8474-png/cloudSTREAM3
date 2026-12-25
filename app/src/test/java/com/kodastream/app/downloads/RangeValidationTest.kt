package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A 206 is not enough on its own: the answer has to start at the byte we asked for. A 206
 * that starts somewhere else used to be spliced in at the requested offset, which puts the
 * wrong bytes in the middle of the file.
 */
class RangeValidationTest {

    @Test
    fun aRangeThatStartsWhereWeAskedIsAccepted() {
        assertEquals(
            ResumeAction.APPEND,
            resumeDecision(100L, 206, "bytes 100-199/1000", 100L),
        )
    }

    @Test
    fun aRangeThatStartsElsewhereIsRefused() {
        assertEquals(ResumeAction.ERROR, resumeDecision(100L, 206, "bytes 0-99/1000", 100L))
        assertEquals(ResumeAction.ERROR, resumeDecision(100L, 206, "bytes 200-299/1000", 100L))
    }

    @Test
    fun aRangeWithNoHeaderIsRefusedWhenResuming() {
        assertEquals(ResumeAction.ERROR, resumeDecision(100L, 206, null, 100L))
        assertEquals(ResumeAction.ERROR, resumeDecision(100L, 206, "", 100L))
    }

    @Test
    fun aRangeShorterThanTheBodyIsRefused() {
        // Body says 50 bytes, header says 100: one of them is lying.
        assertEquals(ResumeAction.ERROR, resumeDecision(100L, 206, "bytes 100-199/1000", 50L))
    }

    @Test
    fun aServerThatIgnoresTheRangeRestartsFromZero() {
        assertEquals(ResumeAction.RESTART_FROM_ZERO, resumeDecision(100L, 200, null, 1000L))
    }

    @Test
    fun aRangeRequestBeyondTheFileRestartsFromZero() {
        assertEquals(ResumeAction.RESTART_FROM_ZERO, resumeDecision(5000L, 416, "bytes */1000", 0L))
    }

    @Test
    fun aWholeFileRequestAcceptsBothAnswers() {
        assertEquals(ResumeAction.APPEND, resumeDecision(0L, 200, null, 1000L))
        assertEquals(ResumeAction.APPEND, resumeDecision(0L, 206, "bytes 0-999/1000", 1000L))
    }

    @Test
    fun aWholeFileRangeThatStartsLateIsRefused() {
        assertEquals(ResumeAction.ERROR, resumeDecision(0L, 206, "bytes 5-999/1000", 995L))
    }

    @Test
    fun theHeaderParserReadsWhatItSays() {
        assertEquals(100L, contentRangeStart("bytes 100-199/1000"))
        assertEquals(0L, contentRangeStart("bytes 0-0/850"))
        assertEquals(null, contentRangeStart(null))
        assertEquals(null, contentRangeStart("bytes */1000"))
    }
}
