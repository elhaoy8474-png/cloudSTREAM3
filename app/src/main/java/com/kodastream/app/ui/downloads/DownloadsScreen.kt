package com.kodastream.app.ui.downloads

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kodastream.app.R
import com.kodastream.app.ui.fx.fxPress
import com.kodastream.app.data.DetailsArgs
import com.kodastream.app.engine.Engine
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
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The accent is the theme's own secondary (violet in the dark palette) so the
 * screen follows the app's Material 3 colours; success green and paused amber
 * are the only two fixed tones, because the theme has no semantic slot for them.
 */
private val SuccessGreen = Color(0xFF4ADE80)
private val PausedAmber = Color(0xFFD9A94B)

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
    var actionSheet by remember { mutableStateOf<Download?>(null) }
    var showTrash by remember { mutableStateOf(false) }
    var trashEntries by remember { mutableStateOf(DownloadLocations.trashEntries(context)) }
    var trashVersion by remember { mutableStateOf(0) }
    var trashExpired by remember { mutableStateOf(0) }
    var emptyTrashAsk by remember { mutableStateOf(false) }
    var pendingPurge by remember { mutableStateOf<DownloadLocations.TrashEntry?>(null) }
    // Seven days, then gone. Nothing newer is removed on its own, and the count is kept
    // so the screen can say what went instead of letting files disappear silently.
    LaunchedEffect(trashVersion) {
        trashExpired = withContext(Dispatchers.IO) { DownloadLocations.purgeExpiredTrash(context) }
        trashEntries = DownloadLocations.trashEntries(context)
    }
    val active = remember(downloads) { filterDownloads(downloads, DownloadTab.ACTIVE) }
    val completed = remember(downloads) { filterDownloads(downloads, DownloadTab.COMPLETED) }
    val shown = if (tab == DownloadTab.ACTIVE) active else completed
    val groups = remember(shown) { groupDownloads(shown) }
    // What is really on disk, trash included. The old line summed the records' byte
    // counters, so a file in the trash read as freed space while it still filled storage.
    var spaceUsed by remember(downloads) { mutableStateOf(downloadSpaceUsed(downloads)) }
    LaunchedEffect(downloads, trashVersion) {
        spaceUsed = withContext(Dispatchers.IO) { diskSpaceUsed(context, downloads) }
    }
    val selecting = selected.isNotEmpty()

    fun toggleSelection(id: String) {
        selected = if (id in selected) selected - id else selected + id
    }

    fun restoreEntry(entry: DownloadLocations.TrashEntry) {
        val restored = DownloadLocations.restoreFromTrash(context, entry) ?: return
        entry.recordJson?.let { json ->
            runCatching {
                val record = com.google.gson.Gson().fromJson(json, Download::class.java)
                DownloadStore.enqueue(context, record.copy(fileUri = restored))
            }
        }
        DownloadLocations.forgetTrashEntry(context, entry)
    }

    fun play(download: Download) {
        val uri = download.fileUri
        if (uri != null && DownloadLocations.exists(context, uri)) {
            // An MP4 with its index at the end is not playable until it is complete. Say
            // so instead of handing the player a file that looks fine and stops.
            if (!DownloadLocations.playableWhileDownloading(context, download)) {
                Toast.makeText(context, R.string.download_not_playable_yet, Toast.LENGTH_LONG).show()
                return
            }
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

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(contentPadding),
    ) {
        Column(Modifier.fillMaxSize()) {
            DownloadsHeader(
                count = downloads.size,
                spaceUsed = spaceUsed,
                selecting = selecting,
                trashCount = trashEntries.size,
                onOpenTrash = { showTrash = true },
                onBack = onBack,
                onSelectAll = { selected = shown.map { it.id }.toSet() },
                onDeleteAll = { showClearAll = true },
            )

            // The queue overview answers "is it working?" before any card is read:
            // what is running, what waits, what broke, and the two bulk controls.
            if (tab == DownloadTab.ACTIVE && active.isNotEmpty() && !selecting) {
                QueueOverview(
                    items = active,
                    onPauseAll = {
                        active.filter {
                            it.state == DownloadStore.STATE_DOWNLOADING ||
                                it.state == DownloadStore.STATE_QUEUED
                        }.forEach { DownloadService.pause(context, it.id) }
                    },
                    onResumeAll = {
                        active.filter {
                            it.state == DownloadStore.STATE_PAUSED ||
                                it.state == DownloadStore.STATE_FAILED
                        }.forEach { DownloadService.resume(context, it.id) }
                    },
                    onRetryFailed = {
                        active.filter { it.state == DownloadStore.STATE_FAILED }
                            .forEach { DownloadService.retry(context, it.id) }
                    },
                )
            }

            DownloadsTabs(
                tab = tab,
                activeCount = active.size,
                completedCount = completed.size,
                onSelect = { value ->
                    tab = value
                    selected = emptySet()
                },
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
                        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(groups, key = { it.key }) { group ->
                            SeriesCard(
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
                                onOpenActions = { actionSheet = it },
                                onOpenSource = { download -> openSource(context, download, onOpenItem) },
                                onDelete = { pendingDelete = it },
                                onPauseAll = {
                                    group.items
                                        .filter {
                                            it.state == DownloadStore.STATE_DOWNLOADING ||
                                                it.state == DownloadStore.STATE_QUEUED
                                        }
                                        .forEach { DownloadService.pause(context, it.id) }
                                },
                                onResumeAll = {
                                    group.items
                                        .filter {
                                            it.state == DownloadStore.STATE_PAUSED ||
                                                it.state == DownloadStore.STATE_FAILED
                                        }
                                        .forEach { DownloadService.resume(context, it.id) }
                                },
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
                    onDelete = { pendingDelete = downloads.filter { it.id in selected } },
                    onClear = { selected = emptySet() },
                )
            }
        }
    }

    if (showTrash) {
        val entries = trashEntries
        val size = entries.sumOf { it.sizeBytes }
        val visible = DownloadLocations.trashIsVisible(context)
        AlertDialog(
            onDismissRequest = { showTrash = false },
            title = { Text(stringResource(R.string.downloads_trash_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(
                            R.string.downloads_trash_summary,
                            entries.size.toString(),
                            Formatter.formatFileSize(context, size),
                        ),
                    )
                    // The purge runs when this opens. Saying so keeps it from reading
                    // as files going missing on their own.
                    if (trashExpired > 0) {
                        Text(
                            stringResource(
                                R.string.downloads_trash_expired,
                                trashExpired.toString(),
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        stringResource(
                            if (visible) R.string.downloads_trash_visible
                            else R.string.downloads_trash_hidden,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (entries.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 240.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            entries.forEach { entry ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.originalName.ifBlank { entry.name },
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = Formatter.formatFileSize(context, entry.sizeBytes),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(onClick = {
                                        restoreEntry(entry)
                                        trashVersion++
                                    }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Restore,
                                            contentDescription = stringResource(
                                                R.string.downloads_trash_restore_one,
                                            ),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    IconButton(onClick = { pendingPurge = entry }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = stringResource(
                                                R.string.downloads_trash_delete_one,
                                            ),
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                        // Both bulk actions live down here, not in the dialog's button
                        // slots: a hand reaching to dismiss a dialog must not be able to
                        // wipe the trash on the way out.
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                entries.forEach { restoreEntry(it) }
                                trashVersion++
                            }) {
                                Text(stringResource(R.string.downloads_trash_restore))
                            }
                            TextButton(onClick = { emptyTrashAsk = true }) {
                                Text(
                                    text = stringResource(R.string.downloads_trash_empty),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTrash = false }) {
                    Text(stringResource(R.string.downloads_trash_close))
                }
            },
        )
    }

    if (emptyTrashAsk) {
        val entries = trashEntries
        AlertDialog(
            onDismissRequest = { emptyTrashAsk = false },
            title = { Text(stringResource(R.string.downloads_trash_empty_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.downloads_trash_empty_body,
                        entries.size.toString(),
                        Formatter.formatFileSize(context, entries.sumOf { it.sizeBytes }),
                    ),
                )
            },
            // Cancel is the right-hand button, where a thumb goes to close a dialog.
            // Emptying the trash is permanent, so it is the deliberate reach instead.
            confirmButton = {
                TextButton(onClick = { emptyTrashAsk = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    entries.forEach { DownloadLocations.purgeTrashEntry(context, it) }
                    emptyTrashAsk = false
                    showTrash = false
                    trashVersion++
                }) {
                    Text(
                        text = stringResource(R.string.downloads_trash_empty),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
        )
    }

    pendingPurge?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingPurge = null },
            title = { Text(stringResource(R.string.downloads_trash_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.downloads_trash_delete_body,
                        entry.originalName.ifBlank { entry.name },
                        Formatter.formatFileSize(context, entry.sizeBytes),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { pendingPurge = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    DownloadLocations.purgeTrashEntry(context, entry)
                    pendingPurge = null
                    trashVersion++
                }) {
                    Text(
                        text = stringResource(R.string.downloads_trash_delete_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
        )
    }

    pendingDelete?.let { records ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.downloads_delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.downloads_delete_confirm_bulk,
                        records.size.toString(),
                        Formatter.formatFileSize(context, records.sumOf { it.receivedBytes }),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteRecords(context, records)
                    selected = emptySet()
                    pendingDelete = null
                    trashVersion++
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
            text = {
                Text(
                    stringResource(
                        R.string.downloads_delete_confirm_bulk,
                        DownloadStore.current(context).size.toString(),
                        Formatter.formatFileSize(
                            context,
                            DownloadStore.current(context).sumOf { it.receivedBytes },
                        ),
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteRecords(context, DownloadStore.current(context))
                    selected = emptySet()
                    showClearAll = false
                    trashVersion++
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

    // One sheet for the episode's own operations: the row keeps only its state.
    actionSheet?.let { target ->
        EpisodeActionsSheet(
            download = target,
            onDismiss = { actionSheet = null },
            onPlay = {
                actionSheet = null
                play(target)
            },
            onAction = { action ->
                actionSheet = null
                act(target, action)
            },
            onOpenSource = {
                actionSheet = null
                openSource(context, target, onOpenItem)
            },
            onDelete = {
                actionSheet = null
                pendingDelete = listOf(target)
            },
        )
    }
}

/** Removes the files, the sidecar subtitle and poster, and the record itself. */
private fun deleteRecords(context: android.content.Context, records: List<Download>) {
    if (records.isEmpty()) return
    records.forEach { download ->
        // Into the trash first. A file that could not be moved stays where it is and
        // keeps its record, so a failed move never loses anything.
        val trashed = DownloadLocations.moveToTrash(
            context,
            download,
            runCatching { com.google.gson.Gson().toJson(download) }.getOrNull(),
        )
        if (trashed == null && download.fileUri != null && DownloadLocations.exists(context, download.fileUri)) {
            return@forEach
        }
        DownloadLocations.delete(context, download.subtitleUri)
        DownloadLocations.delete(context, download.posterUri)
        DownloadStore.remove(context, download.id)
    }
    records.mapNotNull { it.folderUri }.distinct().forEach { folder ->
        DownloadLocations.deleteFolderIfEmpty(context, folder)
    }
}

@Composable
private fun DownloadsHeader(
    count: Int,
    spaceUsed: Long,
    selecting: Boolean,
    trashCount: Int,
    onOpenTrash: () -> Unit,
    onBack: () -> Unit,
    onSelectAll: () -> Unit,
    onDeleteAll: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 6.dp),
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
                .padding(start = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.nav_downloads),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(
                    R.string.downloads_summary,
                    count,
                    Formatter.formatFileSize(context, spaceUsed),
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trashCount > 0 && !selecting) {
            IconButton(onClick = onOpenTrash) {
                Icon(
                    imageVector = Icons.Rounded.RestoreFromTrash,
                    contentDescription = stringResource(R.string.downloads_trash_title),
                    tint = MaterialTheme.colorScheme.secondary,
                )
            }
        }
        if (count > 0 && !selecting) {
            IconButton(onClick = onSelectAll) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.downloads_select),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (count > 0 && !selecting) {
            IconButton(onClick = onDeleteAll) {
                Icon(
                    imageVector = Icons.Rounded.DeleteSweep,
                    contentDescription = stringResource(R.string.downloads_delete_all),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Two pills inside one track, the selected one lifted, with a sliding highlight. */
@Composable
private fun DownloadsTabs(
    tab: DownloadTab,
    activeCount: Int,
    completedCount: Int,
    onSelect: (DownloadTab) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                DownloadTab.ACTIVE to stringResource(
                    R.string.downloads_tab_active,
                    activeCount.toString(),
                ),
                DownloadTab.COMPLETED to stringResource(
                    R.string.downloads_tab_completed,
                    completedCount.toString(),
                ),
            ).forEach { (value, label) ->
                val isSelected = tab == value
                val fill by animateFloatAsState(
                    targetValue = if (isSelected) 1f else 0f,
                    animationSpec = tween(180),
                    label = "tabFill",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = fill),
                        )
                        .pressable { onSelect(value) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SeriesCard(
    group: DownloadGroup,
    expanded: Boolean,
    selecting: Boolean,
    selectedIds: Set<String>,
    onToggleExpand: () -> Unit,
    onToggleSelection: (String) -> Unit,
    onSelectGroup: (Boolean) -> Unit,
    onPlay: (Download) -> Unit,
    onAction: (Download, DownloadAction) -> Unit,
    onOpenActions: (Download) -> Unit,
    onOpenSource: (Download) -> Unit,
    onDelete: (List<Download>) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
) {
    val context = LocalContext.current
    // Only the first few episodes are drawn until he asks for the rest: a series
    // with eleven queued episodes must not push every other card off the screen.
    var showAll by remember(group.key) { mutableStateOf(false) }
    val barOrigin = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        TransformOrigin(1f, 0.5f)
    } else {
        TransformOrigin(0f, 0.5f)
    }
    // The card that is actually moving gets a coloured lift; an idle one sits
    // flat. Elevation is what separates the two in the hand, not another colour.
    val isActive = group.items.any { it.state == DownloadStore.STATE_DOWNLOADING }
    val accent = MaterialTheme.colorScheme.secondary
    val cardShape = RoundedCornerShape(22.dp)
    Surface(
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = if (isActive) 6.dp else 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (isActive) 18.dp else 6.dp,
                shape = cardShape,
                ambientColor = if (isActive) accent.copy(alpha = 0.55f) else Color.Black,
                spotColor = if (isActive) accent.copy(alpha = 0.55f) else Color.Black,
            )
            .border(
                width = 1.dp,
                color = if (isActive) {
                    accent.copy(alpha = 0.45f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                },
                shape = cardShape,
            ),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressable { onToggleExpand() }
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (selecting) {
                    Checkbox(
                        checked = group.items.all { it.id in selectedIds },
                        onCheckedChange = { checked -> onSelectGroup(checked) },
                    )
                }
                val complete = group.progress >= 0.999f
                ProgressRing(
                    progress = group.progress,
                    // Latin digits: with Arabic-Indic numerals a five renders as a
                    // ring that reads as a zero, which made a full queue look empty.
                    label = String.format(Locale.US, "%d%%", (group.progress * 100).toInt()),
                    accent = if (complete) SuccessGreen else MaterialTheme.colorScheme.secondary,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp,
                            lineHeight = 23.sp,
                            letterSpacing = 0.sp,
                        ),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val size = Formatter.formatFileSize(context, group.totalBytes)
                    val season = group.items.firstOrNull { it.season != null }?.season
                    val line = if (season != null && group.size > 1) {
                        stringResource(R.string.downloads_group_line, group.size, size)
                    } else {
                        size
                    }
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            letterSpacing = 0.1.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    StateChips(items = group.items)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp)
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        val fill = animateFloatAsState(
                            targetValue = group.progress.coerceIn(0f, 1f),
                            animationSpec = tween(900, easing = FastOutSlowInEasing),
                            label = "groupBar",
                        )
                        // Scale the layer instead of re-measuring the bar: the animation
                        // then costs a redraw, not a layout pass per frame.
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .graphicsLayer {
                                    scaleX = fill.value
                                    transformOrigin = barOrigin
                                }
                                .clip(CircleShape)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            (if (complete) SuccessGreen else accent).copy(alpha = 0.7f),
                                            if (complete) SuccessGreen else accent,
                                        ),
                                    ),
                                ),
                        )
                    }
                }
                if (!selecting) {
                    // The card's own state icon: stop the series while it moves, start
                    // it while it waits. Tapping it never opens the card, and it never
                    // deletes anything.
                    when (primaryGroupAction(group.items)) {
                        DownloadAction.PAUSE -> RoundIcon(
                            Icons.Rounded.Pause,
                            stringResource(R.string.cd_download_pause),
                            tint = accent,
                        ) { onPauseAll() }

                        DownloadAction.RESUME -> RoundIcon(
                            Icons.Rounded.Download,
                            stringResource(R.string.cd_download_resume),
                            tint = accent,
                        ) { onResumeAll() }

                        else -> Unit
                    }
                }
                RemoteImage(
                    url = group.posterUrl,
                    headers = group.posterHeaders,
                    modifier = Modifier
                        .width(44.dp)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(10.dp)),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(220)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
            ) {
                Column {
                    val all = group.items
                    val visible = if (showAll || all.size <= 3) all else all.take(3)
                    visible.forEach { download ->
                        EpisodeRow(
                            download = download,
                            selecting = selecting,
                            selected = download.id in selectedIds,
                            onToggleSelection = { onToggleSelection(download.id) },
                            onPlay = { onPlay(download) },
                            onAction = { action -> onAction(download, action) },
                            onOpenActions = { onOpenActions(download) },
                            onOpenSource = { onOpenSource(download) },
                            onDelete = { onDelete(listOf(download)) },
                        )
                    }

                    if (all.size > 3) {
                        TextButton(
                            onClick = { showAll = !showAll },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (showAll) {
                                    stringResource(R.string.downloads_show_less)
                                } else {
                                    stringResource(R.string.downloads_show_all_episodes, all.size)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }

                    val canPause = group.items.any {
                        it.state == DownloadStore.STATE_DOWNLOADING || it.state == DownloadStore.STATE_QUEUED
                    }
                    val canResume = group.items.any {
                        it.state == DownloadStore.STATE_PAUSED || it.state == DownloadStore.STATE_FAILED
                    }
                    if (!selecting && (canPause || canResume)) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (canPause) {
                                TextButton(onClick = onPauseAll) {
                                    Text(
                                        text = stringResource(R.string.downloads_pause_all),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            if (canResume) {
                                TextButton(onClick = onResumeAll) {
                                    Text(
                                        text = stringResource(R.string.downloads_resume_all),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Small counted chips: what is running, waiting, paused and failed in this card. */
@Composable
private fun StateChips(items: List<Download>) {
    val running = items.count { it.state == DownloadStore.STATE_DOWNLOADING }
    val queued = items.count { it.state == DownloadStore.STATE_QUEUED }
    val paused = items.count { it.state == DownloadStore.STATE_PAUSED }
    val failed = items.count { it.state == DownloadStore.STATE_FAILED }
    val chips = buildList {
        if (running > 0) add(running to MaterialTheme.colorScheme.secondary)
        val done = items.count { it.state == DownloadStore.STATE_DONE }
        if (done > 0) add(done to SuccessGreen)
        if (queued > 0) add(queued to MaterialTheme.colorScheme.onSurfaceVariant)
        if (paused > 0) add(paused to PausedAmber)
        if (failed > 0) add(failed to MaterialTheme.colorScheme.error)
    }
    if (chips.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        chips.forEach { (value, color) ->
            Surface(
                shape = RoundedCornerShape(7.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(color),
                    )
                    Text(
                        text = String.format(Locale.getDefault(), "%d", value),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * The hero ring. The fill animates whenever the group's progress changes, so a
 * running download moves the ring instead of snapping it.
 */
@Composable
private fun ProgressRing(
    progress: Float,
    label: String,
    size: Dp = 74.dp,
    accent: Color = MaterialTheme.colorScheme.secondary,
) {
    val animated = animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(600),
        label = "ringFill",
    )
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val hasFill = progress > 0f
    // The halo is a radial gradient drawn inside the ring's own canvas, never a blur:
    // one extra draw call, no offscreen pass, and it does not get dearer per card.
    val glow = remember(accent) {
        Brush.radialGradient(listOf(accent.copy(alpha = 0.22f), Color.Transparent))
    }
    val fill = remember(accent) {
        Brush.sweepGradient(listOf(accent, accent.copy(alpha = 0.55f), accent))
    }
    val stroke = with(LocalDensity.current) { 6.dp.toPx() }
    val strokeStyle = remember(stroke) { Stroke(width = stroke, cap = StrokeCap.Round) }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size)) {
        Canvas(Modifier.fillMaxSize()) {
            val inset = stroke / 2f
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            if (hasFill) {
                drawCircle(brush = glow)
            }
            drawArc(
                color = track,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = strokeStyle,
            )
            // Read in the draw phase, so the arc animates without recomposing the card.
            val sweep = 360f * animated.value
            if (sweep > 0f) {
                drawArc(
                    brush = fill,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = strokeStyle,
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun EpisodeRow(
    download: Download,
    selecting: Boolean,
    selected: Boolean,
    onToggleSelection: () -> Unit,
    onPlay: () -> Unit,
    onAction: (DownloadAction) -> Unit,
    onOpenActions: () -> Unit,
    onOpenSource: () -> Unit,
    onDelete: () -> Unit,
) {
    val badge = seasonEpisodeLabel(download.season, download.episode)
    val failed = download.state == DownloadStore.STATE_FAILED
    // A file that is still downloading can be watched when its container allows it. The
    // check reads the box headers, so it is remembered per download rather than per frame.
    val context = LocalContext.current
    val playableWhileDownloading = remember(download.id, download.state) {
        download.state != DownloadStore.STATE_DONE &&
            DownloadLocations.playableWhileDownloading(context, download)
    }
    val playableNow = download.state == DownloadStore.STATE_DONE || playableWhileDownloading
    val barOrigin = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        TransformOrigin(1f, 0.5f)
    } else {
        TransformOrigin(0f, 0.5f)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pressable { if (selecting) onToggleSelection() else onOpenActions() }
            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selecting) {
                Checkbox(checked = selected, onCheckedChange = { onToggleSelection() })
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val name = download.episodeTitle?.takeIf { it.isNotBlank() } ?: download.title
                Text(
                    text = if (badge != null) "$badge  $name" else name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = itemStatusLine(download),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                    ),
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!selecting) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // A finished file keeps its play button: that is the one action
                    // he uses on the completed tab. Everything else moves into the
                    // sheet, so four tiny targets never crowd the row.
                    if (playableNow) {
                        RoundIcon(Icons.Rounded.PlayArrow, stringResource(R.string.play), tint = MaterialTheme.colorScheme.secondary) {
                            onPlay()
                        }
                    }
                    // One state icon that says what this row needs next: stop it while
                    // it runs, start it when it waits, retry it when it failed. The
                    // sheet still holds the destructive cancel.
                    when (primaryRowAction(download.state)) {
                        DownloadAction.PAUSE -> RoundIcon(
                            Icons.Rounded.Pause,
                            stringResource(R.string.cd_download_pause),
                            tint = MaterialTheme.colorScheme.secondary,
                        ) { onAction(DownloadAction.PAUSE) }

                        DownloadAction.RESUME -> RoundIcon(
                            Icons.Rounded.Download,
                            stringResource(R.string.cd_download_resume),
                            tint = MaterialTheme.colorScheme.secondary,
                        ) { onAction(DownloadAction.RESUME) }

                        DownloadAction.RETRY -> RoundIcon(
                            Icons.Rounded.Refresh,
                            stringResource(R.string.cd_download_retry),
                            tint = MaterialTheme.colorScheme.error,
                        ) { onAction(DownloadAction.RETRY) }

                        else -> Unit
                    }
                    RoundIcon(Icons.Rounded.MoreVert, stringResource(R.string.downloads_episode_actions)) {
                        onOpenActions()
                    }
                }
            }
        }
        val fraction = download.progressFraction
        if (download.state == DownloadStore.STATE_DOWNLOADING || download.state == DownloadStore.STATE_PAUSED) {
            val animated = animateFloatAsState(
                targetValue = fraction.coerceIn(0f, 1f),
                animationSpec = tween(700, easing = FastOutSlowInEasing),
                label = "rowFill",
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .graphicsLayer {
                            scaleX = animated.value
                            transformOrigin = barOrigin
                        }
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.7f),
                                    MaterialTheme.colorScheme.secondary,
                                ),
                            ),
                        ),
                )
            }
        }
    }
}

/**
 * Back to where this download came from: the episode page in the app when its
 * extension is still installed, the original page in a browser when it is not.
 * The description says which, so a screen reader user is not surprised by the
 * app closing.
 */
@Composable
private fun SourceIcon(download: Download, onOpenSource: () -> Unit) {
    val inBrowser = DownloadSourceAction.opensInBrowser(
        download = download,
        providerAvailable = Engine.provider(download.apiName) != null,
    )
    // A different mark for each route: the page inside the app, or the globe
    // that means this one leaves for a browser.
    RoundIcon(
        if (inBrowser) Icons.Rounded.Public else Icons.Rounded.OpenInBrowser,
        stringResource(if (inBrowser) R.string.cd_download_open_link else R.string.cd_download_open_page),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        onClick = onOpenSource,
    )
}

/** Runs the plan for a row: the episode page, or the browser as a fallback. */
private fun openSource(context: Context, download: Download, onOpenItem: (DetailsArgs) -> Unit) {
    val providerAvailable = Engine.provider(download.apiName) != null
    when (val plan = DownloadSourceAction.plan(download, providerAvailable)) {
        null -> Toast.makeText(context, R.string.download_source_missing, Toast.LENGTH_SHORT).show()
        is DownloadSourcePlan.EpisodePage -> onOpenItem(plan.args)
        is DownloadSourcePlan.Browser -> {
            // Say it out loud before the app disappears: the extension that
            // made this record is gone, so this opens in a browser instead.
            Toast.makeText(context, R.string.download_source_browser_notice, Toast.LENGTH_SHORT).show()
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(plan.url))
            if (runCatching { context.startActivity(intent) }.isFailure) {
                Toast.makeText(context, R.string.download_source_no_browser, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
private fun RoundIcon(
    image: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
        modifier = Modifier
            .size(36.dp)
            .pressable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(imageVector = image, contentDescription = description, tint = tint, modifier = Modifier.size(18.dp))
        }
    }
}

/** Press feedback: a small, quiet scale-down while the finger is down. */
@Composable
private fun Modifier.pressable(onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    // The shared press effect, so this screen follows the same switches as the
    // rest of the app instead of keeping its own copy of the animation.
    return this
        .fxPress(scaleDown = 0.95f)
        .clickable(interactionSource = interaction, indication = null, onClick = onClick)
}

@Composable
private fun SelectionBar(
    count: Int,
    onPause: () -> Unit,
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
            // Only a delete can remove a file, and it asks first. The X here
            // ends the selection; it used to cancel (and delete) every selected
            // download, which is exactly the press that emptied his library.
            IconButton(onClick = onDelete) {
                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.downloads_delete_file))
            }
            TextButton(onClick = onClear) {
                Text(stringResource(R.string.downloads_clear_selection))
            }
        }
    }
}

/**
 * The line under an episode: percentage, rate and time left while it runs; the
 * fraction when paused; the size when done; the reason when it failed. A host
 * that sends no length is reported in bytes instead of a stuck 0%.
 */
@Composable
private fun itemStatusLine(download: Download): String {
    val context = LocalContext.current
    return when (download.state) {
        DownloadStore.STATE_DONE -> {
            // The bytes on disk, never an estimate: this is the size he checks
            // against the file he got.
            val size = Formatter.formatFileSize(
                context,
                if (download.receivedBytes > 0L) download.receivedBytes else download.totalBytes,
            )
            stringResource(R.string.download_done) + "  •  " + size
        }
        DownloadStore.STATE_DOWNLOADING -> {
            // Nothing has arrived yet: say so instead of printing "0%", which reads as a
            // download that is running and going nowhere.
            if (download.receivedBytes <= 0L && download.hlsSegment <= 0) {
                return stringResource(R.string.download_starting)
            }
            val fraction = download.progressFraction
            // What the bar is filling against, so a download that is nearly
            // done can be told from one that has barely started.
            val size = if (download.totalBytes > 0L) {
                (if (download.totalBytesApproximate) "≈ " else "") +
                    Formatter.formatFileSize(context, download.receivedBytes) +
                    " / " +
                    Formatter.formatFileSize(context, download.totalBytes)
            } else {
                null
            }
            val base = if (fraction >= 0f) {
                stringResource(R.string.download_downloading, (fraction * 100).toInt()) +
                    (size?.let { "  •  " + it } ?: "") +
                    if (download.restartedFromZero) {
                        "  •  " + stringResource(R.string.download_restarted_from_zero)
                    } else {
                        ""
                    }
            } else {
                // Unknown total: show what has arrived so the line never reads 0%.
                stringResource(
                    R.string.download_received,
                    Formatter.formatFileSize(context, download.receivedBytes),
                )
            }
            val rate = download.bytesPerSecond
            if (rate <= 0L) {
                base
            } else {
                val speed = context.getString(R.string.download_speed, Formatter.formatFileSize(context, rate))
                val eta = download.etaSeconds
                if (eta > 0L) {
                    base + "  •  " + speed + "  •  " + context.getString(R.string.download_eta, formatEtaSeconds(eta))
                } else {
                    base + "  •  " + speed
                }
            }
        }
        DownloadStore.STATE_PAUSED -> {
            val fraction = download.progressFraction
            if (fraction >= 0f) {
                stringResource(R.string.download_paused) + "  •  " +
                    stringResource(R.string.download_fraction, (fraction * 100).toInt()) + "  •  " +
                    Formatter.formatFileSize(context, download.receivedBytes)
            } else {
                stringResource(R.string.download_paused)
            }
        }
        DownloadStore.STATE_QUEUED -> {
            val size = Formatter.formatFileSize(context, download.totalBytes.coerceAtLeast(download.receivedBytes))
            if (size.isNotBlank() && (download.totalBytes > 0L || download.receivedBytes > 0L)) {
                stringResource(R.string.download_queued) + "  •  " + size
            } else {
                stringResource(R.string.download_queued)
            }
        }
        else -> if (isExpiredLinkError(download.error)) {
            // With the provider data on the record, the retry arrow mints a fresh link
            // by itself; only a record that cannot be re-resolved still needs adding again.
            if (download.data.isNullOrBlank()) {
                stringResource(R.string.download_link_expired)
            } else {
                stringResource(R.string.download_link_expired_retry)
            }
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

/**
 * The queue at a glance: what is running, waiting, paused and broken, the total
 * speed, and the three bulk controls. It sits above the tabs so the answer comes
 * before any series card is read.
 */
@Composable
private fun QueueOverview(
    items: List<Download>,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
) {
    val context = LocalContext.current
    val running = items.count { it.state == DownloadStore.STATE_DOWNLOADING }
    val queued = items.count { it.state == DownloadStore.STATE_QUEUED }
    val paused = items.count { it.state == DownloadStore.STATE_PAUSED }
    val failed = items.count { it.state == DownloadStore.STATE_FAILED }
    val speed = items
        .filter { it.state == DownloadStore.STATE_DOWNLOADING }
        .sumOf { it.bytesPerSecond.coerceAtLeast(0L) }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .shadow(
                elevation = 8.dp,
                shape = RoundedCornerShape(18.dp),
                ambientColor = Color.Black,
                spotColor = Color.Black,
            )
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                shape = RoundedCornerShape(18.dp),
            ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.downloads_queue_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (speed > 0L) {
                    Text(
                        text = Formatter.formatFileSize(context, speed) + "/s",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (running > 0) {
                    QueueStat(running, stringResource(R.string.manga_downloads_running), MaterialTheme.colorScheme.secondary)
                }
                if (queued > 0) {
                    QueueStat(queued, stringResource(R.string.manga_downloads_queued), MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (paused > 0) {
                    QueueStat(paused, stringResource(R.string.manga_downloads_paused), PausedAmber)
                }
                if (failed > 0) {
                    QueueStat(failed, stringResource(R.string.manga_downloads_failed), MaterialTheme.colorScheme.error)
                }
            }
            Text(
                text = stringResource(
                    R.string.downloads_queue_running,
                    running.toString(),
                    items.size.toString(),
                ),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            // Three actions and a counter cannot share one line at this width: the
            // counter got squeezed into a vertical column of single characters. The
            // actions get their own row, each with the same weight.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (failed > 0) {
                    QueueAction(
                        label = stringResource(R.string.downloads_retry_failed),
                        color = MaterialTheme.colorScheme.error,
                        onClick = onRetryFailed,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (running + queued > 0) {
                    QueueAction(
                        label = stringResource(R.string.downloads_pause_all),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = onPauseAll,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (paused + failed > 0) {
                    QueueAction(
                        label = stringResource(R.string.downloads_resume_all),
                        color = MaterialTheme.colorScheme.secondary,
                        onClick = onResumeAll,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueStat(value: Int, label: String, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = color,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
    }
}

/** One bulk action in the queue panel: same weight, one line, never wrapped. */
@Composable
private fun QueueAction(
    label: String,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(color.copy(alpha = 0.12f))
            .pressable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The episode's own operations, reachable from anywhere on its row. */
@Composable
private fun EpisodeActionsSheet(
    download: Download,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onAction: (DownloadAction) -> Unit,
    onOpenSource: () -> Unit,
    onDelete: () -> Unit,
) {
    val badge = seasonEpisodeLabel(download.season, download.episode)
    val name = download.episodeTitle?.takeIf { it.isNotBlank() } ?: download.title
    // Slides in on the platform's spring and opens fully: a half sheet here only
    // ever hid the last action behind another gesture.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = if (badge != null) "$badge  $name" else name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = itemStatusLine(download),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            )
            when (download.state) {
                DownloadStore.STATE_DOWNLOADING -> {
                    SheetAction(Icons.Rounded.Pause, stringResource(R.string.cd_download_pause)) {
                        onAction(DownloadAction.PAUSE)
                    }
                    SheetAction(Icons.Rounded.OpenInBrowser, stringResource(R.string.downloads_open_source)) {
                        onOpenSource()
                    }
                    SheetAction(
                        Icons.Rounded.Cancel,
                        stringResource(R.string.cd_download_cancel),
                        tint = MaterialTheme.colorScheme.error,
                    ) { onAction(DownloadAction.CANCEL) }
                }
                DownloadStore.STATE_QUEUED -> {
                    SheetAction(Icons.Rounded.OpenInBrowser, stringResource(R.string.downloads_open_source)) {
                        onOpenSource()
                    }
                    SheetAction(
                        Icons.Rounded.Cancel,
                        stringResource(R.string.cd_download_cancel),
                        tint = MaterialTheme.colorScheme.error,
                    ) { onAction(DownloadAction.CANCEL) }
                }
                DownloadStore.STATE_PAUSED -> {
                    SheetAction(
                        Icons.Rounded.PlayArrow,
                        stringResource(R.string.cd_download_resume),
                        tint = MaterialTheme.colorScheme.secondary,
                    ) { onAction(DownloadAction.RESUME) }
                    SheetAction(Icons.Rounded.OpenInBrowser, stringResource(R.string.downloads_open_source)) {
                        onOpenSource()
                    }
                    SheetAction(
                        Icons.Rounded.Cancel,
                        stringResource(R.string.cd_download_cancel),
                        tint = MaterialTheme.colorScheme.error,
                    ) { onAction(DownloadAction.CANCEL) }
                }
                DownloadStore.STATE_FAILED -> {
                    SheetAction(Icons.Rounded.Refresh, stringResource(R.string.cd_download_retry)) {
                        onAction(DownloadAction.RETRY)
                    }
                    SheetAction(Icons.Rounded.OpenInBrowser, stringResource(R.string.downloads_open_source)) {
                        onOpenSource()
                    }
                    SheetAction(
                        Icons.Rounded.Delete,
                        stringResource(R.string.downloads_delete_file),
                        tint = MaterialTheme.colorScheme.error,
                    ) { onDelete() }
                }
                else -> {
                    SheetAction(
                        Icons.Rounded.PlayArrow,
                        stringResource(R.string.play),
                        tint = MaterialTheme.colorScheme.secondary,
                    ) { onPlay() }
                    SheetAction(Icons.Rounded.OpenInBrowser, stringResource(R.string.downloads_open_source)) {
                        onOpenSource()
                    }
                    SheetAction(
                        Icons.Rounded.Delete,
                        stringResource(R.string.downloads_delete_file),
                        tint = MaterialTheme.colorScheme.error,
                    ) { onDelete() }
                }
            }
        }
    }
}

@Composable
private fun SheetAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = tint,
        )
    }
}

/**
 * What the downloads take up on disk, trash included. Reading the files is the only
 * honest answer: a record's byte counter keeps counting a file that has been moved
 * into the trash, and a trashed file still fills storage.
 */
private fun diskSpaceUsed(context: Context, downloads: List<Download>): Long {
    val files = downloads.sumOf { item ->
        val uri = item.fileUri ?: return@sumOf 0L
        runCatching { DownloadLocations.fileLength(context, uri) }.getOrDefault(0L)
    }
    return files + DownloadLocations.trashSizeBytes(context)
}
