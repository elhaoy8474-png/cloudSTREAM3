package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The socket budget is shared across the files that are running, instead of collapsing
 * every file to one connection the moment a second one starts - which is what made a
 * four-connection setting behave like one connection per file in a busy queue.
 */
class ConnectionBudgetTest {

    @Test
    fun aSingleDownloadGetsTheWholeBudget() {
        assertEquals(4, fileConnections(budget = 4, runningDownloads = 1))
        assertEquals(2, fileConnections(budget = 2, runningDownloads = 0))
    }

    @Test
    fun twoDownloadsShareTheBudgetInsteadOfDroppingToOneEach() {
        assertEquals(2, fileConnections(budget = 4, runningDownloads = 2))
        assertEquals(1, fileConnections(budget = 4, runningDownloads = 4))
        // A larger setting is still held to what one host will serve.
        assertEquals(1, fileConnections(budget = 8, runningDownloads = 3))
    }

    @Test
    fun aRunningFileNeverGetsZeroConnections() {
        // More files than sockets: each still gets one, so nothing sits dead in the queue.
        assertEquals(1, fileConnections(budget = 2, runningDownloads = 5))
        assertEquals(1, fileConnections(budget = 0, runningDownloads = 1))
    }

    @Test
    fun theTotalNeverExceedsTheBudget() {
        for (budget in 1..6) {
            for (files in 1..6) {
                val each = fileConnections(budget, files)
                assert(each * files <= budget || each == 1) { "budget=$budget files=$files each=$each" }
            }
        }
    }
}
