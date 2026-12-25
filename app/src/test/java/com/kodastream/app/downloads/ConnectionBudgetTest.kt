package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Two downloads each opening four connections to one host is eight requests at once, and
 * the host answers that with 502s. While more than one download runs, each keeps to one.
 */
class ConnectionBudgetTest {

    @Test
    fun aSingleDownloadKeepsItsConnections() {
        assertEquals(4, effectiveConnections(configured = 4, runningDownloads = 1))
        assertEquals(2, effectiveConnections(configured = 2, runningDownloads = 0))
    }

    @Test
    fun parallelDownloadsShareTheHostOneConnectionEach() {
        assertEquals(1, effectiveConnections(configured = 4, runningDownloads = 2))
        assertEquals(1, effectiveConnections(configured = 8, runningDownloads = 3))
    }

    @Test
    fun aConfiguredZeroStillMeansOne() {
        assertEquals(1, effectiveConnections(configured = 0, runningDownloads = 1))
    }
}
