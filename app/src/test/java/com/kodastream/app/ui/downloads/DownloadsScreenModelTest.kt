package com.kodastream.app.ui.downloads

import com.kodastream.app.data.DownloadStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The downloads screen's list rules, without a device. */
class DownloadsScreenModelTest {

    private fun download(
        id: String,
        apiName: String = "provider",
        url: String = "https://example.com/show",
        title: String = "Show",
        season: Int? = null,
        episode: Int? = null,
        state: String = DownloadStore.STATE_DONE,
        receivedBytes: Long = 0L,
        totalBytes: Long = 0L,
        createdAt: Long = 0L,
        posterUri: String? = null,
        posterUrl: String? = null,
    ) = DownloadStore.Download(
        id = id,
        apiName = apiName,
        url = url,
        title = title,
        season = season,
        episode = episode,
        fileName = "$id.mp4",
        linkUrl = "https://example.com/$id.mp4",
        state = state,
        receivedBytes = receivedBytes,
        totalBytes = totalBytes,
        createdAt = createdAt,
        posterUri = posterUri,
        posterUrl = posterUrl,
    )

    @Test
    fun activeTabHoldsEverythingThatIsNotFinished() {
        val items = listOf(
            download("a", state = DownloadStore.STATE_DOWNLOADING),
            download("b", state = DownloadStore.STATE_QUEUED),
            download("c", state = DownloadStore.STATE_PAUSED),
            download("d", state = DownloadStore.STATE_FAILED),
            download("e", state = DownloadStore.STATE_DONE),
        )
        val active = filterDownloads(items, DownloadTab.ACTIVE).map { it.id }
        assertEquals(listOf("a", "b", "c", "d"), active)
        val completed = filterDownloads(items, DownloadTab.COMPLETED).map { it.id }
        assertEquals(listOf("e"), completed)
    }

    @Test
    fun episodesOfOneTitleShareAGroupInOrder() {
        val items = listOf(
            download("e2", season = 1, episode = 2, createdAt = 20L),
            download("e1", season = 1, episode = 1, createdAt = 10L),
            download("e10", season = 2, episode = 1, createdAt = 30L),
        )
        val groups = groupDownloads(items)
        assertEquals(1, groups.size)
        assertEquals(listOf("e1", "e2", "e10"), groups.first().items.map { it.id })
    }

    @Test
    fun differentTitlesAreDifferentGroupsNewestFirst() {
        val items = listOf(
            download("old-1", url = "https://example.com/old", createdAt = 5L),
            download("new-1", url = "https://example.com/new", createdAt = 50L),
            download("new-2", url = "https://example.com/new", createdAt = 60L),
        )
        val groups = groupDownloads(items)
        assertEquals(2, groups.size)
        assertEquals("new", groups.first().items.first().url.substringAfterLast('/'))
        assertEquals(2, groups.first().size)
    }

    @Test
    fun aProviderChangeDoesNotMergeTwoShows() {
        val items = listOf(
            download("a", apiName = "providerA", url = "https://example.com/show"),
            download("b", apiName = "providerB", url = "https://example.com/show"),
        )
        assertEquals(2, groupDownloads(items).size)
    }

    @Test
    fun theDownloadedPosterWinsOverTheRemoteOne() {
        val items = listOf(
            download("a", posterUri = "file:///poster.jpg", posterUrl = "https://example.com/p.jpg"),
        )
        assertEquals("file:///poster.jpg", groupDownloads(items).first().posterUrl)
    }

    @Test
    fun groupProgressIsTheAverageOfItsEpisodes() {
        val items = listOf(
            download("a", state = DownloadStore.STATE_DONE),
            download("b", state = DownloadStore.STATE_DOWNLOADING, receivedBytes = 50L, totalBytes = 100L),
        )
        val group = groupDownloads(items).first()
        assertEquals(1, group.doneCount)
        assertEquals(1, group.runningCount)
        assertEquals(0.75f, group.progress, 0.001f)
    }

    @Test
    fun spaceUsedCountsFinishedFilesInFullAndTheRestAtWhatArrived() {
        val items = listOf(
            download("a", state = DownloadStore.STATE_DONE, totalBytes = 1_000L, receivedBytes = 1_000L),
            download("b", state = DownloadStore.STATE_DOWNLOADING, totalBytes = 2_000L, receivedBytes = 400L),
            download("c", state = DownloadStore.STATE_FAILED, totalBytes = 0L, receivedBytes = 100L),
        )
        assertEquals(1_500L, downloadSpaceUsed(items))
    }

    @Test
    fun groupSizeUsesTheFinishedSizeOnlyForFinishedItems() {
        val items = listOf(
            download("a", state = DownloadStore.STATE_DONE, totalBytes = 900L, receivedBytes = 900L),
            download("b", state = DownloadStore.STATE_DOWNLOADING, totalBytes = 1_000L, receivedBytes = 250L),
        )
        assertEquals(1_150L, groupDownloads(items).first().totalBytes)
    }

    @Test
    fun seasonEpisodeLabelCoversBothShapes() {
        assertEquals("S01E02", seasonEpisodeLabel(1, 2))
        assertEquals("E02", seasonEpisodeLabel(null, 2))
        assertNull(seasonEpisodeLabel(null, null))
        assertNull(seasonEpisodeLabel(3, null))
    }

    @Test
    fun emptyInputIsAnEmptyScreen() {
        assertTrue(groupDownloads(emptyList()).isEmpty())
        assertTrue(filterDownloads(emptyList(), DownloadTab.ACTIVE).isEmpty())
        assertEquals(0L, downloadSpaceUsed(emptyList()))
    }
}
