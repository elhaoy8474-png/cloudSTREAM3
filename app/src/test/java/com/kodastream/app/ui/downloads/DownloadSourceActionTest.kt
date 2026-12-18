package com.kodastream.app.ui.downloads

import com.kodastream.app.data.DownloadStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the per-row source button goes, and when it is not offered at all. */
class DownloadSourceActionTest {

    private fun record(
        apiName: String = "provider",
        url: String = "https://provider.example/watch/42",
        linkUrl: String = "https://cdn.example/42.mp4",
    ) = DownloadStore.Download(
        id = "$apiName|$url|0|0",
        apiName = apiName,
        url = url,
        title = "Title",
        type = "movie",
        linkUrl = linkUrl,
        fileName = "Title.mp4",
        state = DownloadStore.STATE_FAILED,
    )

    @Test
    fun `with the extension installed it goes to the episode page in the app`() {
        val plan = DownloadSourceAction.plan(record(), providerAvailable = true)
        assertTrue(plan is DownloadSourcePlan.EpisodePage)
        val args = (plan as DownloadSourcePlan.EpisodePage).args
        assertEquals("provider", args.apiName)
        assertEquals("https://provider.example/watch/42", args.url)
        assertEquals("Title", args.title)
    }

    @Test
    fun `without the extension it falls back to the page in a browser`() {
        val plan = DownloadSourceAction.plan(record(), providerAvailable = false)
        assertTrue(plan is DownloadSourcePlan.Browser)
        assertEquals("https://provider.example/watch/42", (plan as DownloadSourcePlan.Browser).url)
    }

    @Test
    fun `a record with no page uses the file link instead`() {
        val plan = DownloadSourceAction.plan(record(url = ""), providerAvailable = true)
        assertTrue(plan is DownloadSourcePlan.Browser)
        assertEquals("https://cdn.example/42.mp4", (plan as DownloadSourcePlan.Browser).url)
    }

    @Test
    fun `a record with nothing to open offers no button`() {
        assertNull(DownloadSourceAction.plan(record(url = "", linkUrl = ""), providerAvailable = false))
    }

    @Test
    fun `the row knows which of the two it will do`() {
        assertTrue(DownloadSourceAction.opensInBrowser(record(), providerAvailable = false))
        assertFalse(DownloadSourceAction.opensInBrowser(record(), providerAvailable = true))
    }
}
