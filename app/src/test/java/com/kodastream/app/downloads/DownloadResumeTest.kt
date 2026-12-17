package com.kodastream.app.downloads

import com.kodastream.app.data.DownloadStore
import com.kodastream.app.ui.downloads.isExpiredLinkError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The queue states that must bring the resume job back, and the failure that means a dead link. */
class DownloadResumeTest {

    private fun record(state: String) = DownloadStore.Download(
        id = "id-$state",
        apiName = "provider",
        url = "https://example.com/watch",
        title = "Title",
        linkUrl = "https://example.com/file.mp4",
        fileName = "file.mp4",
        state = state,
    )

    @Test
    fun queuedAndDownloadingItemsNeedTheResumeJob() {
        assertTrue(hasUnfinishedDownloads(listOf(record(DownloadStore.STATE_QUEUED))))
        assertTrue(hasUnfinishedDownloads(listOf(record(DownloadStore.STATE_DOWNLOADING))))
    }

    @Test
    fun finishedPausedAndFailedItemsDoNot() {
        assertFalse(hasUnfinishedDownloads(emptyList()))
        assertFalse(hasUnfinishedDownloads(listOf(record(DownloadStore.STATE_DONE))))
        assertFalse(hasUnfinishedDownloads(listOf(record(DownloadStore.STATE_PAUSED))))
        assertFalse(hasUnfinishedDownloads(listOf(record(DownloadStore.STATE_FAILED))))
    }

    @Test
    fun onlyAnAuthOrGoneResponseCountsAsAnExpiredLink() {
        assertTrue(isExpiredLinkError("HTTP 401"))
        assertTrue(isExpiredLinkError("HTTP 403"))
        assertTrue(isExpiredLinkError("HTTP 410"))
        assertFalse(isExpiredLinkError("HTTP 500"))
        assertFalse(isExpiredLinkError("HTTP 404"))
        assertFalse(isExpiredLinkError("4010 bytes written"))
        assertFalse(isExpiredLinkError(null))
        assertFalse(isExpiredLinkError(""))
    }
}
