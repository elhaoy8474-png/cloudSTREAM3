package com.kodastream.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferPriorityTest {
    @Test
    fun theChapterQueueGivesWayWhileAVideoDownloadRuns() {
        assertFalse(TransferPriority.userWaiting)
        TransferPriority.userDownloadStarted()
        assertTrue(TransferPriority.userWaiting)
        TransferPriority.userDownloadFinished()
        assertFalse(TransferPriority.userWaiting)
    }

    @Test
    fun twoDownloadsBothHaveToFinishAndTheCountNeverGoesNegative() {
        TransferPriority.userDownloadStarted()
        TransferPriority.userDownloadStarted()
        TransferPriority.userDownloadFinished()
        assertTrue(TransferPriority.userWaiting)
        TransferPriority.userDownloadFinished()
        assertFalse(TransferPriority.userWaiting)
        // A stray extra finish (a job cancelled twice) must not unlock a download
        // that has not started yet.
        TransferPriority.userDownloadFinished()
        assertFalse(TransferPriority.userWaiting)
        TransferPriority.userDownloadStarted()
        assertTrue(TransferPriority.userWaiting)
        TransferPriority.userDownloadFinished()
    }
}
