package com.kodastream.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayheadPositionTest {
    @Test
    fun aWatchedDownloadHoldsTheQueueBack() {
        PlayheadPosition.publish(downloadId = "abc", positionMs = 30_000, durationMs = 120_000, now = 1_000L)
        assertEquals("abc", PlayheadPosition.active(now = 2_000L))
        assertEquals(0.25f, PlayheadPosition.watched()!!.fraction, 0.001f)
    }

    @Test
    fun aStalePlayheadStopsHoldingTheQueue() {
        PlayheadPosition.publish(downloadId = "abc", positionMs = 1_000, durationMs = 0, now = 1_000L)
        assertNull(PlayheadPosition.active(now = 100_000L))
    }

    @Test
    fun stoppingPlaybackReleasesTheQueue() {
        PlayheadPosition.publish(downloadId = "abc", positionMs = 1_000, durationMs = 2_000, now = 1_000L)
        PlayheadPosition.clear("abc")
        assertNull(PlayheadPosition.active(now = 1_001L))
    }

    @Test
    fun aNonLocalStreamPublishesNothing() {
        PlayheadPosition.publish(downloadId = null, positionMs = 5_000, durationMs = 10_000, now = 1_000L)
        assertNull(PlayheadPosition.active(now = 1_001L))
    }
}
