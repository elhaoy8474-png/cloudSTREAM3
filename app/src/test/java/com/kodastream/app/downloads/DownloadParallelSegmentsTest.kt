package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of the parallel HLS segment pool, without a device: how big the
 * pool is, how hard one host may be hit, and how far ahead a window reaches.
 */
class DownloadParallelSegmentsTest {

    @Test
    fun concurrencyIsClampedToTheSupportedRange() {
        assertEquals(1, segmentConcurrency(0))
        assertEquals(1, segmentConcurrency(-4))
        assertEquals(1, segmentConcurrency(1))
        assertEquals(4, segmentConcurrency(4))
        assertEquals(6, segmentConcurrency(6))
        assertEquals(6, segmentConcurrency(20))
        assertEquals(MAX_SEGMENT_CONCURRENCY, segmentConcurrency(Int.MAX_VALUE))
    }

    @Test
    fun perHostCapNeverExceedsTheHostLimit() {
        assertEquals(1, segmentPerHostCap(1))
        assertEquals(2, segmentPerHostCap(2))
        assertEquals(MAX_SEGMENT_REQUESTS_PER_HOST, segmentPerHostCap(4))
        assertEquals(MAX_SEGMENT_REQUESTS_PER_HOST, segmentPerHostCap(5))
        assertEquals(MAX_SEGMENT_REQUESTS_PER_HOST, segmentPerHostCap(6))
        // A pool smaller than the host limit keeps its own, smaller cap.
        assertTrue(segmentPerHostCap(3) <= 3)
    }

    @Test
    fun windowStagesTwoSegmentsPerPermit() {
        assertEquals(8, segmentWindowEnd(index = 0, total = 100, concurrency = 4))
        assertEquals(2, segmentWindowEnd(index = 0, total = 100, concurrency = 1))
        assertEquals(100, segmentWindowEnd(index = 96, total = 100, concurrency = 4))
        assertEquals(100, segmentWindowEnd(index = 99, total = 100, concurrency = 4))
        // Never past the end, never behind the cursor.
        assertEquals(100, segmentWindowEnd(index = 100, total = 100, concurrency = 6))
        assertTrue(segmentWindowEnd(index = 5, total = 100, concurrency = 6) > 5)
    }

    @Test
    fun windowIsClampedForOutOfRangeConcurrency() {
        assertEquals(2, segmentWindowEnd(index = 0, total = 100, concurrency = 0))
        assertEquals(12, segmentWindowEnd(index = 0, total = 100, concurrency = 99))
    }

    @Test
    fun tempNamesAreStableAndDistinct() {
        assertEquals("0.part", segmentTempName(0))
        assertEquals("12.part", segmentTempName(12))
        assertTrue(segmentTempName(1) != segmentTempName(11))
        // The append order comes from the staged list, not from sorting names,
        // so a name only has to be unique per index.
        assertEquals("7.part".removeSuffix(".part").toInt(), 7)
    }

    @Test
    fun everyStagedSegmentIsAppendedOnceInPlaylistOrder() {
        val appends = stagedAppendOrder(windowStart = 10, stagedCount = 8, total = 100)
        assertEquals((10 until 18).toList(), appends.map { it.segmentIndex })
        assertEquals((0 until 8).toList(), appends.map { it.position })
    }

    @Test
    fun theCursorLandsOneSegmentPastEachAppend() {
        // Walking a window the way the downloader does. A cursor that jumps two
        // places per file leaves the segments in between out of the file while
        // the index still reaches the end of the playlist.
        val appends = stagedAppendOrder(windowStart = 0, stagedCount = 8, total = 100)
        var cursor = 0
        for (append in appends) {
            assertEquals(cursor, append.segmentIndex)
            cursor = append.segmentIndex + 1
        }
        assertEquals(8, cursor)
    }

    @Test
    fun aWindowNeverAppendsPastTheEndOfThePlaylist() {
        val appends = stagedAppendOrder(windowStart = 96, stagedCount = 8, total = 100)
        assertEquals((96 until 100).toList(), appends.map { it.segmentIndex })
    }
}
