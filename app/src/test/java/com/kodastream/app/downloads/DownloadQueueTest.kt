package com.kodastream.app.downloads

import com.kodastream.app.data.DownloadStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQueueTest {

    private fun createDownload(
        id: String,
        state: String = DownloadStore.STATE_QUEUED,
        createdAt: Long = 0L,
        episode: Int? = null,
    ): DownloadStore.Download {
        return DownloadStore.Download(
            id = id,
            apiName = "provider",
            url = "https://example.com/$id",
            title = "Title $id",
            fileName = "$id.mp4",
            linkUrl = "https://example.com/video/$id.mp4",
            state = state,
            episode = episode,
            createdAt = createdAt,
        )
    }

    @Test
    fun calculateAvailableSlotsCorrectly() {
        assertEquals(2, calculateAvailableSlots(maxConcurrent = 2, activeCount = 0))
        assertEquals(1, calculateAvailableSlots(maxConcurrent = 2, activeCount = 1))
        assertEquals(0, calculateAvailableSlots(maxConcurrent = 2, activeCount = 2))
        assertEquals(0, calculateAvailableSlots(maxConcurrent = 2, activeCount = 3))
        assertEquals(3, calculateAvailableSlots(maxConcurrent = 3, activeCount = 0))
        assertEquals(0, calculateAvailableSlots(maxConcurrent = 1, activeCount = 1))
    }

    @Test
    fun selectCandidatesRespectsAvailableSlots() {
        val items = listOf(
            createDownload("ep1"),
            createDownload("ep2"),
            createDownload("ep3"),
        )
        val selected = selectQueuedCandidates(
            queued = items,
            activeIds = emptySet(),
            availableSlots = 2,
        )
        assertEquals(2, selected.size)
        assertEquals("ep1", selected[0].id)
        assertEquals("ep2", selected[1].id)
    }

    @Test
    fun selectCandidatesFiltersOutActiveItems() {
        val items = listOf(
            createDownload("ep1"),
            createDownload("ep2"),
            createDownload("ep3"),
        )
        val selected = selectQueuedCandidates(
            queued = items,
            activeIds = setOf("ep1"),
            availableSlots = 2,
        )
        assertEquals(2, selected.size)
        assertEquals("ep2", selected[0].id)
        assertEquals("ep3", selected[1].id)
    }

    @Test
    fun selectCandidatesFiltersOutNonQueuedStates() {
        val items = listOf(
            createDownload("ep1", DownloadStore.STATE_DOWNLOADING),
            createDownload("ep2", DownloadStore.STATE_PAUSED),
            createDownload("ep3", DownloadStore.STATE_QUEUED),
            createDownload("ep4", DownloadStore.STATE_DONE),
            createDownload("ep5", DownloadStore.STATE_FAILED),
            createDownload("ep6", DownloadStore.STATE_QUEUED),
        )
        val selected = selectQueuedCandidates(
            queued = items,
            activeIds = emptySet(),
            availableSlots = 5,
        )
        assertEquals(2, selected.size)
        assertEquals("ep3", selected[0].id)
        assertEquals("ep6", selected[1].id)
    }

    @Test
    fun selectCandidatesReturnsEmptyWhenNoSlotsAvailable() {
        val items = listOf(
            createDownload("ep1"),
            createDownload("ep2"),
        )
        val selected = selectQueuedCandidates(
            queued = items,
            activeIds = emptySet(),
            availableSlots = 0,
        )
        assertTrue(selected.isEmpty())
    }

    @Test
    fun queueStartsInTheOrderEpisodesWereAdded() {
        // The store hands the list over newest-first, which is how a paused episode
        // used to make the queue jump to the last episode added.
        val storeOrder = (16 downTo 4).map { episode ->
            createDownload(
                id = "ep$episode",
                createdAt = episode.toLong(),
                episode = episode,
            )
        }
        val selected = selectQueuedCandidates(
            queued = storeOrder,
            activeIds = emptySet(),
            availableSlots = 1,
        )
        assertEquals(1, selected.size)
        assertEquals("ep4", selected[0].id)
    }

    @Test
    fun aBatchQueuedInOneMillisecondStillStartsInEpisodeOrder() {
        val storeOrder = (16 downTo 4).map { episode ->
            createDownload(id = "ep$episode", createdAt = 1_000L, episode = episode)
        }
        val selected = selectQueuedCandidates(
            queued = storeOrder,
            activeIds = emptySet(),
            availableSlots = 3,
        )
        assertEquals(listOf("ep4", "ep5", "ep6"), selected.map { it.id })
    }

    @Test
    fun pausingOneEpisodeHandsTheSlotToTheNextInQueueOrder() {
        val items = listOf(
            createDownload("ep16", createdAt = 16L, episode = 16),
            createDownload("ep5", createdAt = 5L, episode = 5),
            createDownload("ep4", state = DownloadStore.STATE_PAUSED, createdAt = 4L, episode = 4),
        )
        val selected = selectQueuedCandidates(
            queued = items,
            activeIds = emptySet(),
            availableSlots = 1,
        )
        assertEquals("ep5", selected[0].id)
    }
}
