package com.kodastream.app.ui.downloads

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kodastream.app.R
import com.kodastream.app.data.DetailsArgs
import com.kodastream.app.data.DownloadLocations
import com.kodastream.app.data.DownloadStore
import com.kodastream.app.data.DownloadStore.Download
import com.kodastream.app.data.HistoryStore.HistoryEntry
import com.kodastream.app.data.PlayerArgs
import com.kodastream.app.downloads.DownloadService
import com.kodastream.app.ui.components.EmptyBox
import com.kodastream.app.ui.components.RemoteImage
import com.kodastream.app.ui.library.formatEtaSeconds
import com.kodastream.app.ui.library.resolveDownloadErrorLabel
import com.kodastream.app.ui.settings.ConnectedChoiceGroup

/**
 * The downloads screen: two tabs, one card per title, live progress inside each
 * card, and every action reachable without leaving the screen. The Library tab
 * keeps its compact section; this is the full view of the same records.
 */
@Composable
fun DownloadsScreen(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpenItem: (DetailsArgs) -> Unit,
    onResume: (PlayerArgs) -> Unit,
) {
    val context = LocalContext.current
    var downloads by remember { mutableStateOf(DownloadStore.current(context)) }
    LaunchedEffect(Unit) {
        DownloadStore.entries.collect { updated -> updated?.let { downloads = it } }
    }

    var tab by remember { mutableStateOf(DownloadTab.ACTIVE) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var collapsed by remember { mutableStateOf(setOf<String>()) }
    var pendingDelete by remember { mutableStateOf<List<Download>?>(null) }
    var showClearAll by remember { mutableStateOf(false) }

    val active = remember(downloads) { filterDownloads(downloads, DownloadTab.ACTIVE) }
    val completed = remember(downloads) { filterDownloads(downloads, DownloadTab.COMPLETED) }
    val shown = if (tab == DownloadTab.ACTIVE) active else completed
    val groups = remember(shown) { groupDownloads(shown) }
    val spaceUsed = remember(downloads) { downloadSpaceUsed(downloads) }
    val selecting = selected.isNotEmpty()

    fun toggleSelection(id: String) {
        selected = if (id in selected) selected - id else selected + id
    }

    fun play(download: Download) {
        val uri = download.fileUri
        if (uri != null && DownloadLocations.exists(context, uri)) {
            val offlineSub = download.subtitleUri?.takeIf { DownloadLocations.exists(context, it) }
            onResume(
                PlayerArgs(
                    apiName = download.apiName,
                    data = uri,
                    title = download.title,
                    subtitle = download.episodeTitle,
                    resumeKey = "local|${download.id}",
                    offlineSubtitleUri = offlineSub,
                    offlineSubtitleLang = download.subLang,
                    history = HistoryEntry(
                        key = "${download.apiName}|${download.url}",
                        apiName = download.apiName,
                        url = download.url,
                        title = download.title,
                        posterUrl = download.posterUrl,
                        posterHeaders = download.posterHeaders,
                        type = download.type,
                        season = download.season,
                        episode = download.episode,
                        episodeTitle = download.episodeTitle,
                        data = uri,
                        subtitle = null,
                        resumeKey = "local|${download.id}",
                    ),
                ),
            )
        } else {
            // The file vanished: the details page explains why.
            onOpenItem(
                DetailsArgs(
                    apiName = download.apiName,
                    url = download.url,
                    title = download.title,
                    posterUrl = download.posterUrl,
                    posterHeaders = download.posterHeaders,
                ),
            )
        }
    }

    fun act(download: Download, action: DownloadAction) {
        when (action) {
            DownloadAction.PAUSE -> DownloadService.pause(context, download.id)
            DownloadAction.RESUME -> DownloadService.resume(context, download.id)
            DownloadAction.RETRY -> DownloadService.retry(context, download.id)
            DownloadAction.CANCEL -> DownloadService.cancel(context, download.id)
        }
    }

    Box(Modifier.fillMaxSize().padding(contentPadding)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.nav_downloads),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(
                            R.string.downloads_summary,
                            downloads.size,
                            Formatter.formatFileSize(context, spaceUsed),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (downloads.isNotEmpty() && !selecting) {
                    IconButton(onClick = { selected = shown.map { it.id }.toSet() }) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = stringResource(R.string.downloads_select),
                        )
                    }
                    IconButton(onClick = { showClearAll = true }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.downloads_delete_all),
                        )
                    }
                }
            }

            ConnectedChoiceGroup(
                options = listOf(DownloadTab.ACTIVE, DownloadTab.COMPLETED),
                selected = tab,
                label = { value ->
                    if (value == DownloadTab.ACTIVE) {
                        stringResource(R.string.downloads_tab_active, active.size)
                    } else {
                        stringResource(R.string.downloads_tab_completed, completed.size)
                    }
                },
                onSelect = { value ->
                    tab = value
                    selected = emptySet()
                },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            Box(Modifier.weight(1f)) {
                if (shown.isEmpty()) {
                    EmptyBox(
                        title = stringResource(
                            if (tab == DownloadTab.ACTIVE) {
                                R.string.downloads_active_empty_title
                            } else {
                                R.string.downloads_completed_empty_title
                            },
                        ),
                        hint = stringResource(
                            if (tab == DownloadTab.ACTIVE) {
                                R.string.downloads_active_empty_hint
                            } else {
                                R.string.downloads_completed_empty_hint
                            },
                        ),
                    ) {
                        Icon(
                            imageVector = if (tab == DownloadTab.ACTIVE) {
                                Icons.Rounded.Download
                            } else {
                                Icons.Rounded.DownloadDone
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.size(48.dp),
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(groups, key = { it.key }) { group ->
                            GroupCard(
                                group = group,
                                expanded = group.key !in collapsed,
                                selecting = selecting,
                                selectedIds = selected,
                                onToggleExpand = {
                                    collapsed = if (group.key in collapsed) {
                                        collapsed - group.key
                                    } else {
                                        collapsed + group.key
                                    }
                                },
                                onToggleSelection = { toggleSelection(it) },
                                onSelectGroup = { select ->
                                    selected = if (select) {
                                        selected + group.items.map { it.id }
                                    } else {
                                        selected - group.items.map { it.id }.toSet()
                                    }
                                },
                                onPlay = { play(it) },
                                onAction = { download, action -> act(download, action) },
                                onDelete = { pendingDelete = it },
                            )
                        }
                    }
                }
            }

            if (selecting) {
                SelectionBar(
                    count = selected.size,
                    onPause = {
                        downloads.filter { it.id in selected }.forEach { DownloadService.pause(context, it.id) }
                        selected = emptySet()
                    },
                    onCancel = {
                        downloads.filter { it.id in selected }.forEach { DownloadService.cancel(context, it.id) }
                        selected = emptySet()
                    },
                    onDelete = { pendingDelete = downloads.filter { it.id in selected } },
                    onClear = { selected = emptySet() },
                )
            }
        }
    }

    pendingDelete?.let { records ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.downloads_delete_confirm_title)) },
            text = { Text(stringResource(R.string.downloads_delete_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteRecords(context, records)
                    selected = emptySet()
                    pendingDelete = null
                }) {
                    Text(stringResource(R.string.downloads_delete_file))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showClearAll) {
        AlertDialog(
            onDismissRequest = { showClearAll = false },
            title = { Text(stringResource(R.string.downloads_delete_all)) },
            text = { Text(stringResource(R.string.downloads_delete_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteRecords(context, DownloadStore.current(context))
                    selected = emptySet()
                    showClearAll = false
                }) {
                    Text(stringResource(R.string.downloads_delete_file))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAll = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** Removes the files, the sidecar subtitle and poster, and the record itself. */
private fun deleteRecords(context: android.content.Context, records: List<Download>) {
    if (records.isEmpty()) return
    records.forEach { download ->
        DownloadLocations.delete(context, download.fileUri)
        DownloadLocations.delete(context, download.subtitleUri)
        DownloadLocations.delete(context, download.posterUri)
        DownloadStore.remove(context, download.id)
    }
    records.mapNotNull { it.folderUri }.distinct().forEach { folder ->
        DownloadLocations.deleteFolderIfEmpty(context, folder)
    }
}

@Composable
private fun SelectionBar(
    count: Int,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.downloads_selection_count, count),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onPause) {
                Icon(Icons.Rounded.Pause, contentDescription = stringResource(R.string.downloads_bulk_pause))
            }
            IconButton(onClick = onCancel) {
                Icon(Icons.Rounded.Cancel, contentDescription = stringResource(R.string.downloads_bulk_cancel))
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.downloads_delete_file))
            }
            TextButton(onClick = onClear) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

@Composable
private fun GroupCard(
    group: DownloadGroup,
    expanded: Boolean,
    selecting: Boolean,
    selectedIds: Set<String>,
    onToggleExpand: () -> Unit,
    onToggleSelection: (String) -> Unit,
    onSelectGroup: (Boolean) -> Unit,
    onPlay: (Download) -> Unit,
    onAction: (Download, DownloadAction) -> Unit,
    onDelete: (List<Download>) -> Unit,
) {
    val context = LocalContext.current
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (selecting) {
                    Checkbox(
                        checked = group.items.all { it.id in selectedIds },
                        onCheckedChange = { checked -> onSelectGroup(checked) },
                    )
                }
                RemoteImage(
                    url = group.posterUrl,
                    headers = group.posterHeaders,
                    modifier = Modifier
                        .width(52.dp)
                        .aspectRatio(2f / 3f)
                        .clip(MaterialTheme.shapes.small),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val size = Formatter.formatFileSize(context, group.totalBytes)
                    val line = if (group.size > 1) {
                        stringResource(R.string.downloads_group_line, group.doneCount, group.size, size)
                    } else {
                        size
                    }
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (group.progress > 0f && group.progress < 1f) {
                        LinearProgressIndicator(
                            progress = { group.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp)
                                .height(4.dp),
                        )
                    }
                }
                if (!selecting && group.size > 1) {
                    IconButton(onClick = { onDelete(group.items) }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.downloads_delete_title),
                        )
                    }
                }
                IconButton(onClick = onToggleExpand) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = stringResource(
                            if (expanded) R.string.cd_collapse else R.string.cd_expand,
                        ),
                    )
                }
            }

            if (expanded) {
                group.items.forEach { download ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    ItemRow(
                        download = download,
                        selecting = selecting,
                        selected = download.id in selectedIds,
                        onToggleSelection = { onToggleSelection(download.id) },
                        onPlay = { onPlay(download) },
                        onAction = { action -> onAction(download, action) },
                        onDelete = { onDelete(listOf(download)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ItemRow(
    download: Download,
    selecting: Boolean,
    selected: Boolean,
    onToggleSelection: () -> Unit,
    onPlay: () -> Unit,
    onAction: (DownloadAction) -> Unit,
    onDelete: () -> Unit,
) {
    val badge = seasonEpisodeLabel(download.season, download.episode)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (selecting) {
            Checkbox(checked = selected, onCheckedChange = { onToggleSelection() })
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val name = download.episodeTitle?.takeIf { it.isNotBlank() } ?: download.title
            Text(
                text = if (badge != null) "$badge  $name" else name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = itemStatusLine(download),
                style = MaterialTheme.typography.labelSmall,
                color = if (download.state == DownloadStore.STATE_FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (download.state == DownloadStore.STATE_DOWNLOADING || download.state == DownloadStore.STATE_PAUSED) {
                val fraction = download.progressFraction
                if (fraction >= 0f) {
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
                }
            }
        }
        if (!selecting) {
            when (download.state) {
                DownloadStore.STATE_DOWNLOADING -> {
                    IconButton(onClick = { onAction(DownloadAction.PAUSE) }) {
                        Icon(Icons.Rounded.PauseCircle, stringResource(R.string.cd_download_pause))
                    }
                    IconButton(onClick = { onAction(DownloadAction.CANCEL) }) {
                        Icon(Icons.Rounded.Cancel, stringResource(R.string.cd_download_cancel))
                    }
                }
                DownloadStore.STATE_PAUSED -> {
                    IconButton(onClick = { onAction(DownloadAction.RESUME) }) {
                        Icon(
                            imageVector = Icons.Rounded.PlayCircle,
                            contentDescription = stringResource(R.string.cd_download_resume),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton(onClick = { onAction(DownloadAction.CANCEL) }) {
                        Icon(Icons.Rounded.Cancel, stringResource(R.string.cd_download_cancel))
                    }
                }
                DownloadStore.STATE_QUEUED -> {
                    IconButton(onClick = { onAction(DownloadAction.CANCEL) }) {
                        Icon(Icons.Rounded.Cancel, stringResource(R.string.cd_download_cancel))
                    }
                }
                DownloadStore.STATE_FAILED -> {
                    IconButton(onClick = { onAction(DownloadAction.RETRY) }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.cd_download_retry),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Rounded.Delete, stringResource(R.string.downloads_delete_file))
                    }
                }
                DownloadStore.STATE_DONE -> {
                    IconButton(onClick = onPlay) {
                        Icon(
                            imageVector = Icons.Rounded.PlayCircle,
                            contentDescription = stringResource(R.string.play),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Rounded.Delete, stringResource(R.string.downloads_delete_file))
                    }
                }
            }
        }
    }
}

/** "42% • 1.2 MB/s • 3:45 left", or the state on its own when there is no rate yet. */
@Composable
private fun itemStatusLine(download: Download): String {
    val context = LocalContext.current
    return when (download.state) {
        DownloadStore.STATE_DONE -> {
            val size = Formatter.formatFileSize(context, download.totalBytes.coerceAtLeast(download.receivedBytes))
            stringResource(R.string.download_done) + "  •  " + size
        }
        DownloadStore.STATE_DOWNLOADING -> {
            val fraction = download.progressFraction
            val percent = if (fraction >= 0f) (fraction * 100).toInt() else 0
            val base = stringResource(R.string.download_downloading, percent) +
                if (download.restartedFromZero) {
                    "  •  " + stringResource(R.string.download_restarted_from_zero)
                } else {
                    ""
                }
            val rate = download.bytesPerSecond
            if (rate <= 0L) {
                base
            } else {
                val speed = context.getString(R.string.download_speed, Formatter.formatFileSize(context, rate))
                val eta = download.etaSeconds
                if (eta > 0L) {
                    base + "  •  " + speed + "  •  " +
                        context.getString(R.string.download_eta, formatEtaSeconds(eta))
                } else {
                    base + "  •  " + speed
                }
            }
        }
        DownloadStore.STATE_PAUSED -> stringResource(R.string.download_paused)
        DownloadStore.STATE_QUEUED -> stringResource(R.string.download_queued)
        else -> if (isExpiredLinkError(download.error)) {
            stringResource(R.string.download_link_expired)
        } else {
            resolveDownloadErrorLabel(download.error, stringResource(R.string.download_failed))
        }
    }
}

/**
 * A 401, 403 or 410 on a stored link almost always means the host's signed URL
 * expired: the file cannot continue until the episode is added again.
 */
internal fun isExpiredLinkError(error: String?): Boolean {
    val text = error ?: return false
    return Regex("""HTTP\s*(401|403|410)\b""").containsMatchIn(text)
}
