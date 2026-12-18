package com.kodastream.app.downloads

import com.kodastream.app.data.DownloadStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The HLS resume rules, without a device: a killed download must never append
 * a segment the file already holds.
 */
class DownloadHlsResumeTest {

    private fun hlsDownload(
        receivedBytes: Long = 0L,
        totalBytes: Long = 0L,
        bytesPerSecond: Long = 0L,
    ) = DownloadStore.Download(
        id = "provider|https://example.com/title|1|2",
        apiName = "provider",
        url = "https://example.com/title",
        title = "Title",
        fileName = "Title S01E02.mp4",
        linkUrl = "https://example.com/title/index.m3u8",
        streamType = "hls",
        receivedBytes = receivedBytes,
        totalBytes = totalBytes,
        bytesPerSecond = bytesPerSecond,
    )

    @Test
    fun killedMidSegmentDropsThePartialTail() {
        // The process died after segment 6 reached the file but before its index
        // was committed: the record still says five segments and 1000 bytes.
        val plan = planHlsResume(committedSegment = 5, committedOffset = 1000L, actualLength = 1750L)
        assertEquals(5, plan.startIndex)
        assertEquals(1000L, plan.truncateTo)
        assertFalse(plan.rewriteInit)
    }

    @Test
    fun cleanBoundaryKeepsTheFileUntouched() {
        val plan = planHlsResume(committedSegment = 5, committedOffset = 1000L, actualLength = 1000L)
        assertEquals(5, plan.startIndex)
        assertEquals(1000L, plan.truncateTo)
        assertFalse(plan.rewriteInit)
    }

    @Test
    fun recordAheadOfTheFileStartsOver() {
        val plan = planHlsResume(committedSegment = 5, committedOffset = 1000L, actualLength = 400L)
        assertEquals(0, plan.startIndex)
        assertEquals(0L, plan.truncateTo)
        assertTrue(plan.rewriteInit)
    }

    @Test
    fun initSegmentOnlyResumesAfterIt() {
        // An fMP4 init segment is in the file, no media segment is complete yet.
        val plan = planHlsResume(committedSegment = 0, committedOffset = 300L, actualLength = 300L)
        assertEquals(0, plan.startIndex)
        assertEquals(300L, plan.truncateTo)
        assertFalse(plan.rewriteInit)
    }

    @Test
    fun initSegmentWithAPartialTailIsCutBack() {
        val plan = planHlsResume(committedSegment = 0, committedOffset = 300L, actualLength = 640L)
        assertEquals(0, plan.startIndex)
        assertEquals(300L, plan.truncateTo)
        assertFalse(plan.rewriteInit)
    }

    @Test
    fun legacyRecordWithoutOffsetKeepsOldBehaviour() {
        // Records written before this change carry no offset; the file is kept.
        val plan = planHlsResume(committedSegment = 5, committedOffset = 0L, actualLength = 1750L)
        assertEquals(5, plan.startIndex)
        assertEquals(1750L, plan.truncateTo)
        assertFalse(plan.rewriteInit)
    }

    @Test
    fun legacyRecordWithUnexplainedBytesStartsOver() {
        val plan = planHlsResume(committedSegment = 0, committedOffset = 0L, actualLength = 500L)
        assertEquals(0, plan.startIndex)
        assertEquals(0L, plan.truncateTo)
        assertTrue(plan.rewriteInit)
    }

    @Test
    fun freshRecordStartsAtZero() {
        val plan = planHlsResume(committedSegment = 0, committedOffset = 0L, actualLength = 0L)
        assertEquals(0, plan.startIndex)
        assertEquals(0L, plan.truncateTo)
        assertFalse(plan.rewriteInit)
    }

    @Test
    fun negativeInputsAreClamped() {
        val plan = planHlsResume(committedSegment = -3, committedOffset = -10L, actualLength = -1L)
        assertEquals(0, plan.startIndex)
        assertEquals(0L, plan.truncateTo)
        assertFalse(plan.rewriteInit)
    }

    @Test
    fun rateIsSoothedAcrossTicks() {
        assertEquals(1000L, smoothedBytesPerSecond(previous = 0L, deltaBytes = 1000L, elapsedMs = 1000L))
        assertEquals(1000L, smoothedBytesPerSecond(previous = 1000L, deltaBytes = 1000L, elapsedMs = 1000L))
        val slowed = smoothedBytesPerSecond(previous = 1000L, deltaBytes = 100L, elapsedMs = 1000L)
        assertTrue(slowed in 1L..999L)
        assertEquals(1000L, smoothedBytesPerSecond(previous = 1000L, deltaBytes = 0L, elapsedMs = 1000L))
        assertEquals(1000L, smoothedBytesPerSecond(previous = 1000L, deltaBytes = 500L, elapsedMs = 0L))
        assertEquals(0L, smoothedBytesPerSecond(previous = 0L, deltaBytes = 0L, elapsedMs = 0L))
    }

    @Test
    fun etaComesFromTheMeasuredRate() {
        assertEquals(10L, hlsDownload(receivedBytes = 500L, totalBytes = 1500L, bytesPerSecond = 100L).etaSeconds)
        assertEquals(0L, hlsDownload(receivedBytes = 500L, totalBytes = 1500L, bytesPerSecond = 0L).etaSeconds)
        assertEquals(0L, hlsDownload(receivedBytes = 500L, totalBytes = 0L, bytesPerSecond = 100L).etaSeconds)
        assertEquals(0L, hlsDownload(receivedBytes = 1500L, totalBytes = 1500L, bytesPerSecond = 100L).etaSeconds)
    }
}
