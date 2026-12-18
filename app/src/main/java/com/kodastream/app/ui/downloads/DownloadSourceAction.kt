package com.kodastream.app.ui.downloads

import com.kodastream.app.data.DetailsArgs
import com.kodastream.app.data.DownloadStore

/** Where the "open the source" button on a download goes. */
sealed interface DownloadSourcePlan {
    /** The episode page inside the app, where it can be downloaded again. */
    data class EpisodePage(val args: DetailsArgs) : DownloadSourcePlan

    /** The original page in a browser, when the app cannot show it itself. */
    data class Browser(val url: String) : DownloadSourcePlan
}

object DownloadSourceAction {
    /**
     * A download records the page it came from, so a dead link does not mean
     * searching for the episode again. When the extension that produced the
     * record is still installed the button goes back to that episode page
     * inside the app, where the quality can be picked and the download started
     * again. When the extension is gone, or the record has no page, it falls
     * back to the page in a browser; the caller says which of the two it is.
     */
    fun plan(download: DownloadStore.Download, providerAvailable: Boolean): DownloadSourcePlan? {
        if (providerAvailable && download.url.isNotBlank()) {
            return DownloadSourcePlan.EpisodePage(
                DetailsArgs(
                    apiName = download.apiName,
                    url = download.url,
                    title = download.title,
                    posterUrl = download.posterUrl,
                    posterHeaders = download.posterHeaders,
                ),
            )
        }
        val fallback = download.url.ifBlank { download.linkUrl }.trim()
        return if (fallback.isEmpty()) null else DownloadSourcePlan.Browser(fallback)
    }

    /** True when the button will leave the app, which the row says out loud. */
    fun opensInBrowser(download: DownloadStore.Download, providerAvailable: Boolean): Boolean =
        plan(download, providerAvailable) is DownloadSourcePlan.Browser
}
