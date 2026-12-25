package com.kodastream.app.ui.downloads

import androidx.compose.runtime.Immutable
import com.kodastream.app.data.DownloadStore
import java.util.Locale

/** The two halves of the downloads screen. */
internal enum class DownloadTab { ACTIVE, COMPLETED }

/** What a row's buttons ask the download service to do. */
internal enum class DownloadAction { PAUSE, RESUME, RETRY, CANCEL }

/**
 * The one action an episode's own state calls for, shown as the row's single icon.
 * A finished file has no state action (it gets the play button instead), and a
 * cancel stays in the sheet because it is destructive and has to confirm.
 */
internal fun primaryRowAction(state: String): DownloadAction? = when (state) {
    DownloadStore.STATE_DOWNLOADING -> DownloadAction.PAUSE
    // Not started yet: the icon is a download arrow and the tap starts it now.
    DownloadStore.STATE_QUEUED -> DownloadAction.RESUME
    DownloadStore.STATE_PAUSED -> DownloadAction.RESUME
    DownloadStore.STATE_FAILED -> DownloadAction.RETRY
    else -> null
}

/**
 * The same idea for a whole series card: if anything in it is moving, the card's
 * action is to stop them; otherwise it starts whatever is waiting.
 */
internal fun primaryGroupAction(items: List<DownloadStore.Download>): DownloadAction? = when {
    items.isEmpty() -> null
    items.any { it.state == DownloadStore.STATE_DOWNLOADING } -> DownloadAction.PAUSE
    items.any { it.state == DownloadStore.STATE_QUEUED } -> DownloadAction.RESUME
    items.any { it.state == DownloadStore.STATE_PAUSED } -> DownloadAction.RESUME
    items.any { it.state == DownloadStore.STATE_FAILED } -> DownloadAction.RESUME
    else -> null
}

/**
 * One card on the screen: a series' episodes under one title, or a single
 * movie on its own.
 */
@Immutable
internal data class DownloadGroup(
    val key: String,
    val title: String,
    val posterUrl: String?,
    val posterHeaders: Map<String, String>?,
    val items: List<DownloadStore.Download>,
) {
    val size: Int get() = items.size

    val doneCount: Int get() = items.count { it.state == DownloadStore.STATE_DONE }

    val runningCount: Int get() = items.count { it.state == DownloadStore.STATE_DOWNLOADING }

    /** Finished files at their full size, the rest at what already arrived. */
    val totalBytes: Long
        get() = items.sumOf { if (it.state == DownloadStore.STATE_DONE) it.totalBytes.coerceAtLeast(it.receivedBytes) else it.receivedBytes }

    /** 0f..1f across the whole group, so a season fills up as its episodes finish. */
    val progress: Float
        get() {
            if (items.isEmpty()) return 0f
            val sum = items.sumOf { it.progressFraction.coerceIn(0f, 1f).toDouble() }
            return (sum / items.size).toFloat()
        }
}

internal fun filterDownloads(downloads: List<DownloadStore.Download>, tab: DownloadTab): List<DownloadStore.Download> =
    when (tab) {
        DownloadTab.ACTIVE -> downloads.filter { it.state != DownloadStore.STATE_DONE }
        DownloadTab.COMPLETED -> downloads.filter { it.state == DownloadStore.STATE_DONE }
    }

/**
 * Groups by title (provider plus details url), newest title first, with the
 * episodes of a season in their own order.
 */
internal fun groupDownloads(downloads: List<DownloadStore.Download>): List<DownloadGroup> =
    downloads
        .groupBy { "${it.apiName}|${it.url}" }
        .map { (key, list) ->
            val ordered = list.sortedWith(
                compareBy({ it.season ?: 0 }, { it.episode ?: 0 }, { it.createdAt }),
            )
            val first = ordered.first()
            DownloadGroup(
                key = key,
                title = first.title,
                posterUrl = first.posterUri ?: first.posterUrl,
                posterHeaders = first.posterHeaders,
                items = ordered,
            )
        }
        .sortedByDescending { group -> group.items.maxOf { it.createdAt } }

/** Space the downloads take on disk. */
internal fun downloadSpaceUsed(downloads: List<DownloadStore.Download>): Long =
    downloads.sumOf { item ->
        if (item.state == DownloadStore.STATE_DONE) {
            item.totalBytes.coerceAtLeast(item.receivedBytes)
        } else {
            item.receivedBytes
        }
    }

/** "S01E02" for an episode, "E02" when only the episode number is known. */
internal fun seasonEpisodeLabel(season: Int?, episode: Int?): String? = when {
    season != null && episode != null -> String.format(Locale.US, "S%02dE%02d", season, episode)
    episode != null -> String.format(Locale.US, "E%02d", episode)
    else -> null
}
