package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of the rolling HLS pipeline, without a device: which segments the
 * appender may write next, and how often the resume point is committed.
 *
 * The pipeline exists because a fixed window made the network wait while the
 * append ran, and because one failed segment used to drop the whole episode to
 * one connection. Neither of those is a timing measurement, so both are
 * checkable here as pure rules.
 */
class HlsPipelineTest {

    @Test
    fun theAppenderWritesOnlyTheContiguousRunFromTheCursor() {
        // Segment 4 landed before 2, but nothing past 2 can be written until 2 is.
        val staged = setOf(2, 4, 5, 6)
        assertEquals(0, readyRunLength(0, 10) { it in staged })
        assertEquals(1, readyRunLength(2, 10) { it in staged })
        assertEquals(0, readyRunLength(3, 10) { it in staged })
        assertEquals(3, readyRunLength(4, 10) { it in staged })
    }

    @Test
    fun aRunNeverPassesTheEndOfThePlaylist() {
        assertEquals(4, readyRunLength(96, 100) { true })
        assertEquals(0, readyRunLength(100, 100) { true })
        assertEquals(0, readyRunLength(0, 0) { true })
    }

    @Test
    fun anEmptyLookaheadAppendsNothing() {
        assertEquals(0, readyRunLength(0, 5) { false })
    }

    @Test
    fun theResumePointIsCommittedOnCountOrClock() {
        // Nothing appended yet and the clock just started: nothing to commit.
        assertFalse(shouldCommitResume(segmentsSince = 0, sinceCommitMs = 0))
        // The first append of a download has no commit behind it, so the clock
        // is already past the interval and it commits.
        assertTrue(shouldCommitResume(segmentsSince = 0, sinceCommitMs = HLS_COMMIT_INTERVAL_MS))
        // A couple of segments and no time gone by: keep fetching.
        assertFalse(shouldCommitResume(segmentsSince = 1, sinceCommitMs = 200))
        assertFalse(shouldCommitResume(segmentsSince = HLS_COMMIT_SEGMENTS - 1, sinceCommitMs = 200))
        // Enough segments since the last commit: due.
        assertTrue(shouldCommitResume(segmentsSince = HLS_COMMIT_SEGMENTS, sinceCommitMs = 0))
        // Or enough time: due, even for one segment.
        assertTrue(shouldCommitResume(segmentsSince = 1, sinceCommitMs = HLS_COMMIT_INTERVAL_MS))
        assertFalse(shouldCommitResume(segmentsSince = 1, sinceCommitMs = HLS_COMMIT_INTERVAL_MS - 1))
    }

    @Test
    fun oneSegmentRetriesWithGrowingBackoffAndStopsGrowing() {
        assertEquals(500L, segmentRetryDelayMs(0))
        assertEquals(500L, segmentRetryDelayMs(1))
        assertEquals(1_000L, segmentRetryDelayMs(2))
        assertEquals(2_000L, segmentRetryDelayMs(3))
        assertEquals(4_000L, segmentRetryDelayMs(4))
        assertEquals(8_000L, segmentRetryDelayMs(5))
        assertEquals(8_000L, segmentRetryDelayMs(50))
    }

    @Test
    fun aSlowSegmentHoldsTheCursorWithoutDroppingTheSegmentsBehindIt() {
        // Segments 1..11 land first and segment 0 arrives last. The appender
        // must wait at 0 and then write the whole playlist, once, in order -
        // not skip ahead, and not lose what was already staged.
        val total = 12
        val staged = LinkedHashSet<Int>()
        val written = ArrayList<Int>()
        var cursor = 0
        for (index in listOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 1, 2, 0)) {
            staged.add(index)
            val run = readyRunLength(cursor, total) { it in staged }
            if (run == 0) continue
            for (append in stagedAppendOrder(cursor, run, total)) {
                assertTrue(staged.remove(append.segmentIndex))
                written.add(append.segmentIndex)
            }
            cursor += run
        }
        assertEquals((0 until total).toList(), written)
        assertEquals(total, cursor)
        assertTrue(staged.isEmpty())
    }

    @Test
    fun aRunThatLandsInOrderIsWrittenAsItArrives() {
        // Nothing about the pipeline may wait for a window: as each segment
        // lands, the next one is due and goes out.
        val total = 6
        val staged = LinkedHashSet<Int>()
        val writtenAtArrival = ArrayList<Int>()
        var cursor = 0
        for (index in 0 until total) {
            staged.add(index)
            val run = readyRunLength(cursor, total) { it in staged }
            assertEquals(1, run)
            for (append in stagedAppendOrder(cursor, run, total)) {
                staged.remove(append.segmentIndex)
                writtenAtArrival.add(append.segmentIndex)
            }
            cursor += run
        }
        assertEquals((0 until total).toList(), writtenAtArrival)
    }
}
