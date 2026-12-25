package com.kodastream.app.downloads

import com.kodastream.app.data.DownloadStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lifecycle rules behind "no two writers on one file". A paused download keeps its
 * job in `active` until the socket is really closed, so the queue must not start a
 * second job for that id; these tests pin the rule the pump relies on.
 */
class DownloadLifecycleTest {

    private fun download(id: String, state: String = DownloadStore.STATE_QUEUED) =
        DownloadStore.Download(
            id = id,
            apiName = "provider",
            url = "https://example.com/$id",
            title = "Title $id",
            fileName = "$id.mp4",
            linkUrl = "https://example.com/video/$id.mp4",
            state = state,
            createdAt = 0L,
        )

    @Test
    fun aQueuedIdThatIsStillActiveIsNotStartedAgain() {
        val queued = listOf(download("ep1"), download("ep2"))
        // ep1's job is still winding down after a pause: it must not get a second job.
        val picked = selectQueuedCandidates(
            queued = queued,
            activeIds = setOf("ep1"),
            availableSlots = 2,
        )
        assertEquals(listOf("ep2"), picked.map { it.id })
    }

    @Test
    fun noCandidatesWhileEverySlotIsTaken() {
        val queued = listOf(download("ep1"), download("ep2"))
        val picked = selectQueuedCandidates(
            queued = queued,
            activeIds = setOf("ep1", "ep2"),
            availableSlots = 0,
        )
        assertTrue(picked.isEmpty())
    }

    @Test
    fun aPausedRecordIsNotAPumpCandidate() {
        // Pause leaves the state PAUSED; only QUEUED items are ever picked.
        val queued = listOf(download("ep1", DownloadStore.STATE_PAUSED), download("ep2"))
        val picked = selectQueuedCandidates(
            queued = queued,
            activeIds = emptySet(),
            availableSlots = 2,
        )
        assertEquals(listOf("ep2"), picked.map { it.id })
    }

    @Test
    fun aStartedIdLeavesTheQueue() {
        // Once a job owns an id, the pump will not hand it out again; the store also
        // refuses a second record with the same id, so one file has one owner.
        val queued = listOf(download("ep1"), download("ep2"), download("ep3"))
        val picked = selectQueuedCandidates(
            queued = queued,
            activeIds = setOf("ep1"),
            availableSlots = 3,
        )
        assertEquals(listOf("ep2", "ep3"), picked.map { it.id })
    }
}
