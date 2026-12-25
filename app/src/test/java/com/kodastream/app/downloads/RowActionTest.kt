package com.kodastream.app.downloads

import com.kodastream.app.data.DownloadStore
import com.kodastream.app.ui.downloads.DownloadAction
import com.kodastream.app.ui.downloads.primaryGroupAction
import com.kodastream.app.ui.downloads.primaryRowAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The single icon each row and card carries must match what the row is doing. */
class RowActionTest {

    private fun item(state: String, id: String = state) = DownloadStore.Download(
        id = id,
        apiName = "provider",
        url = "https://example.com/$id",
        title = "Title",
        fileName = "$id.mp4",
        linkUrl = "https://example.com/$id.mp4",
        state = state,
        createdAt = 0L,
    )

    @Test
    fun aRunningEpisodeOffersPause() {
        assertEquals(DownloadAction.PAUSE, primaryRowAction(DownloadStore.STATE_DOWNLOADING))
    }

    @Test
    fun aWaitingOrStoppedEpisodeOffersStart() {
        assertEquals(DownloadAction.RESUME, primaryRowAction(DownloadStore.STATE_QUEUED))
        assertEquals(DownloadAction.RESUME, primaryRowAction(DownloadStore.STATE_PAUSED))
    }

    @Test
    fun aFailedEpisodeOffersRetry() {
        assertEquals(DownloadAction.RETRY, primaryRowAction(DownloadStore.STATE_FAILED))
    }

    @Test
    fun aFinishedEpisodeHasNoStateAction() {
        assertNull(primaryRowAction(DownloadStore.STATE_DONE))
    }

    @Test
    fun aSeriesStopsWhenAnythingInItIsMoving() {
        val items = listOf(
            item(DownloadStore.STATE_DONE, "a"),
            item(DownloadStore.STATE_DOWNLOADING, "b"),
            item(DownloadStore.STATE_QUEUED, "c"),
        )
        assertEquals(DownloadAction.PAUSE, primaryGroupAction(items))
    }

    @Test
    fun aWaitingSeriesStarts() {
        val items = listOf(
            item(DownloadStore.STATE_QUEUED, "b"),
            item(DownloadStore.STATE_PAUSED, "c"),
        )
        assertEquals(DownloadAction.RESUME, primaryGroupAction(items))
    }

    @Test
    fun aFinishedSeriesHasNoAction() {
        assertNull(primaryGroupAction(listOf(item(DownloadStore.STATE_DONE, "a"))))
        assertNull(primaryGroupAction(emptyList()))
    }
}
