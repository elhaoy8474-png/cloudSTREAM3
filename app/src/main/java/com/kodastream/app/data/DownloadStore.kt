package com.kodastream.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.kodastream.app.R
import com.lagradost.cloudstream3.utils.DataStore.getKey
import com.lagradost.cloudstream3.utils.DataStore.setKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * The download list: one JSON record per file, same persistence and same
 * in-memory-plus-background-write pattern as History. Each record carries
 * its own full file URI, so entries keep playing and keep being deletable
 * even after the download location changes under them.
 */
object DownloadStore {
    const val STATE_QUEUED = "queued"
    const val STATE_DOWNLOADING = "downloading"
    const val STATE_PAUSED = "paused"
    const val STATE_FAILED = "failed"
    const val STATE_DONE = "done"

    /**
     * Why an item ended up failed. Only [FAILURE_NETWORK] is retried on its own;
     * the rest need the user, because repeating them just burns data.
     */
    const val FAILURE_NETWORK = "network"
    const val FAILURE_SPACE = "space"
    const val FAILURE_SERVER = "server"
    const val FAILURE_OTHER = "other"
    /** The connection was there but the server stopped answering in time. Retried. */
    const val FAILURE_TIMEOUT = "timeout"
    /** Writing to the file failed: no space, no permission, a dead URI. Not retried. */
    const val FAILURE_STORAGE = "storage"
    /** The user stopped it. Never shown as a failure and never retried on its own. */
    const val FAILURE_CANCELLED = "cancelled"

    data class Download(
        /** idOf(): provider|details url|season|episode - matches the watched-store granularity. */
        val id: String,
        val apiName: String,
        val url: String,
        val title: String,
        val posterUrl: String? = null,
        val posterHeaders: Map<String, String>? = null,
        /** movie | series | anime */
        val type: String = "movie",
        val season: Int? = null,
        val episode: Int? = null,
        val episodeTitle: String? = null,
        val year: Int? = null,
        val linkUrl: String,
        val linkName: String = "",
        val quality: Int = -1,
        val headers: Map<String, String> = emptyMap(),
        /** direct | hls (dash is rejected before enqueue). */
        val streamType: String = "direct",
        /** The provider data string, so the episode can also be streamed. */
        val data: String? = null,
        val fileName: String,
        /** The title's own folder this file lives in - stable across downloads and restarts. */
        val folderUri: String? = null,
        val fileUri: String? = null,
        /** Internal-storage thumbnail; the user's folder holds only video files. */
        val posterUri: String? = null,
        /** The provider's subtitle track to save beside the video, when there is one. */
        val subLang: String? = null,
        val subUrl: String? = null,
        val subtitleUri: String? = null,
        val state: String = STATE_QUEUED,
        /**
         * True when he paused this on purpose. A pause the app made itself (a stale
         * notification, a stop that was not his) leaves it false, so the queue can pick
         * the file up again without waiting for a tap that will never come.
         */
        val pausedByUser: Boolean = false,
        /**
         * The phase the download is in right now: refresh, playlist, segments, transfer.
         * Written so that a download that goes quiet names the wait it died in, in the
         * log and in the message the watchdog leaves behind.
         */
        val stage: String = "",
        val receivedBytes: Long = 0,
        val totalBytes: Long = 0,
        /** Where an interrupted HLS download continues from. */
        val hlsSegment: Int = 0,
        /**
         * The identity of the playlist that index was measured in. A segment number
         * means nothing in a different playlist, so a changed one restarts the file
         * instead of splicing two streams at a boundary that does not exist.
         */
        val hlsPlaylistKey: String = "",
        val hlsTotal: Int = 0,
        val hlsInitWritten: Boolean = false,
        /**
         * The file length that belongs to [hlsSegment]: the byte count the file
         * had once that many segments were complete. A resume cuts the file back
         * to it, so a segment that was written but never committed is fetched
         * again instead of being appended a second time. 0 means "not recorded",
         * which is what records written by older versions carry.
         */
        val hlsSegmentOffset: Long = 0,
        /** Last measured rate in bytes per second; 0 while nothing is moving. */
        val bytesPerSecond: Long = 0,
        /**
         * Multi-connection progress for a direct file: how many fixed-size
         * pieces are already in the target, and the target length that belongs
         * to them. A resume cuts back to that length before fetching the next
         * piece, so a killed download never duplicates or loses bytes. 0 means
         * the file is downloaded on one connection, which is also what records
         * written by older versions carry.
         */
        val directPieces: Int = 0,
        val directPieceOffset: Long = 0,
        /** Size of every piece but the last, and the total the layout was built for. */
        val directPieceSize: Long = 0,
        val directTotal: Long = 0,
        /**
         * The ETag the host gave for this file, sent back as If-Range on every resume.
         * Without it a file that was replaced at the same URL resumed into a corrupt
         * result: the old prefix stayed and the new bytes were appended after it.
         */
        val etag: String = "",
        /** The Last-Modified fallback for hosts that send no ETag. Same job as [etag]. */
        val lastModified: String = "",
        /**
         * The name the file is written under while it is incomplete, e.g. "episode.part.mp4".
         * A finished download is renamed to [fileName] in one step, so a half-written file
         * never shows up in the library under the name it will keep. Empty on records that
         * predate the part name.
         */
        val partName: String = "",
        /**
         * True when the host ignored a Range request and this file had to start
         * again from zero. The screen shows it so a download that jumps back to
         * 0% does not look stuck. Cleared once the file completes.
         */
        val restartedFromZero: Boolean = false,
        /**
         * True when [totalBytes] is an estimate worked out from the HLS
         * playlist's duration and bitrate rather than a size the host stated,
         * so the screen can say "about" instead of claiming a number.
         */
        val totalBytesApproximate: Boolean = false,
        val error: String? = null,
        /**
         * The kind of failure behind [error], or null when the item is not failed.
         * A network failure is not a dead download: it is picked up again as soon
         * as there is a link, without the user tapping anything.
         */
        val failureKind: String? = null,
        /**
         * Link URLs already tried for this record. A provider can offer several
         * mirrors; a refresh walks them instead of handing back the same dead one.
         */
        val triedLinkUrls: List<String> = emptyList(),
        /**
         * Epoch milliseconds before which a parked item must not be started again.
         * 0 means "ready now". A download that lost its network is parked rather
         * than failed, so the queue owns bringing it back.
         */
        val retryAt: Long = 0L,
        /**
         * Epoch milliseconds when [linkUrl] was last minted from the provider. 0 means
         * the link is the one captured when the download was queued, which may already
         * be hours old by the time the episode's turn comes.
         */
        val linkRefreshedAt: Long = 0L,
        /**
         * Epoch milliseconds when this download last wrote a byte or committed a
         * segment. Zero means "not recorded yet". The engine fails a download that
         * has not moved for ten minutes while a network is up, so a host that hangs
         * cannot leave it waiting forever behind a 0 percent bar.
         */
        val lastProgressAt: Long = 0L,
        val createdAt: Long = 0,
    ) {
        val isHls: Boolean get() = streamType == "hls"
        /**
         * 0f..1f while downloading, or -1 when the size is still unknown.
         *
         * Bytes are the truth whenever a total is known, so the bar fills at
         * the rate the file actually grows. A segment count only stands in
         * while the playlist has not told us how big the file is yet.
         */
        val progressFraction: Float
            get() = when {
                state == STATE_DONE -> 1f
                totalBytes > 0 -> receivedBytes.toFloat() / totalBytes
                isHls -> if (hlsTotal > 0) hlsSegment.toFloat() / hlsTotal else -1f
                else -> -1f
            }

        /** Seconds left at the measured rate, or 0 when the size or rate is unknown. */
        val etaSeconds: Long
            get() {
                val rate = bytesPerSecond
                if (rate <= 0L || totalBytes <= receivedBytes) return 0L
                return (totalBytes - receivedBytes) / rate
            }
    }

    private const val STORE_KEY = "downloads"
    private const val MAX_ENTRIES = 500

    private val _entries = MutableStateFlow<List<Download>?>(null)
    val entries: StateFlow<List<Download>?> = _entries.asStateFlow()

    @Volatile
    private var loaded = false

    /** Why the last enqueue was refused, so the screen can say it instead of doing nothing. */
    @Volatile
    var lastEnqueueRejection: String? = null

    @Volatile
    private var appContext: Context? = null

    // Serialization of the download list happens here, never on the main thread.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val debouncer = Debouncer(delayMs = 2_000L, maxDelayMs = 2_000L, scope = scope) {
        val list = _entries.value.orEmpty()
        // Same gate as publish(): a debounced snapshot must not land on top of a newer
        // one that was written while it waited.
        val ticket = writes.ticket()
        appContext?.let { ctx ->
            writes.write(ticket) { ctx.setKey(STORE_KEY, list) }
        }
    }

    val isDirty: Boolean
        get() = debouncer.isDirty

    fun current(context: Context): List<Download> {
        appContext = context.applicationContext
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    loaded = true
                    _entries.value = context.getKey<List<Download>>(STORE_KEY).orEmpty()
                }
            }
        }
        return _entries.value.orEmpty()
    }

    fun idOf(apiName: String, url: String, season: Int?, episode: Int?): String =
        "$apiName|$url|${season ?: -1}|${episode ?: -1}"

    fun find(context: Context, id: String): Download? = current(context).firstOrNull { it.id == id }

    /** False when this id is already in the list; nothing is overwritten. */
    fun enqueue(context: Context, download: Download): Boolean {
        synchronized(this) {
            val existing = current(context)
            if (existing.any { it.id == download.id }) return false
            if (existing.size >= MAX_ENTRIES) {
                // Taking the list down to MAX_ENTRIES silently dropped the oldest record
                // while its file stayed on disk: a file the app could no longer see, play
                // or delete. Refuse the new one and say why instead.
                lastEnqueueRejection = context.getString(com.kodastream.app.R.string.downloads_list_full)
                android.util.Log.w("DownloadStore", "enqueue(): the list is full ($MAX_ENTRIES), refusing ${download.id}")
                return false
            }
            lastEnqueueRejection = null
            // The provider minted this link a moment ago, when he tapped download. Without
            // the stamp the service treated it as ancient, asked the provider for a fresh
            // one before the first byte, and sat at 0 bytes while that call ran.
            val stamped = if (download.linkRefreshedAt == 0L) {
                download.copy(linkRefreshedAt = System.currentTimeMillis())
            } else {
                download
            }
            publish(context, listOf(stamped) + existing)
            return true
        }
    }

    /** State transitions (QUEUED->DOWNLOADING, DOWNLOADING->PAUSED, etc.) persist synchronously without debounce. */
    fun updateState(
        context: Context,
        id: String,
        newState: String,
        error: String? = null,
        failureKind: String? = null,
    ) {
        synchronized(this) {
            appContext = context.applicationContext
            val next = current(context).map {
                if (it.id == id) {
                    it.copy(state = newState, error = error, failureKind = failureKind)
                } else {
                    it
                }
            }
            publish(context, next)
        }
    }

    /** Progress ticks update memory immediately and schedule a debounced write to avoid disk thrash. */
    fun updateProgress(
        context: Context,
        id: String,
        bytes: Long,
        total: Long = 0L,
        hlsSegment: Int? = null,
        hlsInitWritten: Boolean? = null,
        hlsSegmentOffset: Long? = null,
        bytesPerSecond: Long? = null,
        directPieces: Int? = null,
        directPieceOffset: Long? = null,
    ) {
        synchronized(this) {
            appContext = context.applicationContext
            val next = current(context).map { entry ->
                if (entry.id == id) {
                    entry.copy(
                        // Bytes moved, so the download is alive. The stall rules measure
                        // from here; without this they measured the download's age.
                        lastProgressAt = System.currentTimeMillis(),
                        receivedBytes = bytes,
                        totalBytes = if (total > 0L) total else entry.totalBytes,
                        hlsSegment = hlsSegment ?: entry.hlsSegment,
                        hlsInitWritten = hlsInitWritten ?: entry.hlsInitWritten,
                        hlsSegmentOffset = hlsSegmentOffset ?: entry.hlsSegmentOffset,
                        bytesPerSecond = bytesPerSecond ?: entry.bytesPerSecond,
                        directPieces = directPieces ?: entry.directPieces,
                        directPieceOffset = directPieceOffset ?: entry.directPieceOffset,
                    )
                } else {
                    entry
                }
            }
            _entries.value = next
            debouncer.schedule()
        }
    }

    fun update(context: Context, id: String, transform: (Download) -> Download) {
        synchronized(this) {
            publish(context, current(context).map { if (it.id == id) transform(it) else it })
        }
    }

    fun remove(context: Context, id: String) {
        synchronized(this) {
            publish(context, current(context).filter { it.id != id })
        }
    }

    fun clear(context: Context) {
        synchronized(this) {
            publish(context, emptyList())
        }
    }

    /** Flushes any pending debounced progress updates synchronously to disk if dirty. */
    fun flush(context: Context) {
        synchronized(this) {
            appContext = context.applicationContext
            debouncer.flush()
        }
    }

    private fun publish(context: Context, next: List<Download>) {
        appContext = context.applicationContext
        debouncer.cancel()
        _entries.value = next
        val ticket = writes.ticket()
        scope.launch { writes.write(ticket) { context.setKey(STORE_KEY, next) } }
    }

    /** Serialises the writes so the newest list is the one that lands on disk. */
    private val writes = SnapshotWriter()
}

/**
 * Writes snapshots one at a time and drops a write that a newer one has already
 * overtaken. Without this, two coroutines could finish out of order and an older
 * download list (say, PAUSED) could land after a newer one (DOWNLOADING), which the
 * app then reloaded as the truth.
 */
internal class SnapshotWriter {
    private val gate = Any()
    private var issued = 0L
    private var written = 0L

    /** A ticket in submission order. Take it before launching the write. */
    fun ticket(): Long = synchronized(gate) { ++issued }

    fun write(ticket: Long, write: () -> Unit) {
        synchronized(gate) {
            if (ticket < written) return
            written = ticket
            write()
        }
    }
}

/**
 * Where downloads land and how to write there. Two modes from one setting:
 * the app's default folder inside app-specific external storage, or any
 * folder the user picked through SAF (tree URI + persistable permission).
 * No MANAGE_EXTERNAL_STORAGE, ever.
 */
object DownloadLocations {

    /** The app's own folder in app-specific external storage - no permission needed. */
    fun defaultDir(context: Context): File =
        File(
            context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
            context.getString(R.string.app_name),
        ).apply { mkdirs() }

    /** The picked tree, if it still exists and is still writable; clears the pref when it is not. */
    fun validTree(context: Context): DocumentFile? {
        val uri = AppPrefs.downloadTreeUri(context) ?: return null
        val parsed = Uri.parse(uri)
        val granted = context.contentResolver.persistedUriPermissions.any {
            it.uri == parsed && it.isWritePermission
        }
        return if (granted) DocumentFile.fromTreeUri(context, parsed) else null
    }

    /** Takes write access to a user-picked folder and stores it; false when it is not writable. */
    fun adoptTree(context: Context, uri: Uri): Boolean {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
        }
        // canWrite() reports the document's own flag, not what we were actually granted,
        // so a tree whose write permission was dropped still reads as writable. Ask the
        // grant table instead: it is the thing createDocument will be judged by.
        val granted = runCatching {
            context.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isWritePermission
            }
        }.getOrDefault(false)
        if (!granted) return false
        AppPrefs.setDownloadTreeUri(context, uri.toString())
        // Records made before this pick still name the folder they were created in. Left
        // alone, every unfinished download would look for a document in a tree we no
        // longer hold and fail with "cannot reach the download folder". Forget the folder
        // on the ones that do not live under the new tree, so the next run makes a title
        // folder where he just pointed us. Finished files keep their own URI.
        runCatching {
            val treeId = DocumentsContract.getTreeDocumentId(uri)
            DownloadStore.current(context)
                .filter { it.state != DownloadStore.STATE_DONE && it.folderUri != null }
                .filter { record ->
                    val folder = record.folderUri!!
                    val docId = runCatching {
                        DocumentsContract.getDocumentId(Uri.parse(folder))
                    }.getOrNull()
                    !folder.startsWith("content://") || docId == null || !treeHolds(treeId, docId)
                }
                .forEach { record ->
                    DownloadStore.update(context, record.id) { it.copy(folderUri = null) }
                }
        }
        return true
    }

    /**
     * Whether a folder document belongs to a tree, by document id.
     *
     * SAF document ids are the tree id for the root and either "id/child" or "id:child"
     * for anything below it, depending on the provider. Pure, so it is unit tested.
     */
    internal fun treeHolds(treeDocId: String, docId: String): Boolean {
        if (docId == treeDocId) return true
        return docId.startsWith("$treeDocId/") || docId.startsWith("$treeDocId:")
    }

    /** Refuse to start a file when the volume is this close to full. */
    private const val MIN_FREE_BYTES = 200L * 1024L * 1024L

    /** What the settings row shows: the picked folder's name, or the default path. */
    fun readableLocation(context: Context): String {
        val tree = AppPrefs.downloadTreeUri(context)?.let { Uri.parse(it) }
        return if (tree != null) {
            val name = DocumentFile.fromTreeUri(context, tree)?.name
                ?: DocumentsContract.getTreeDocumentId(tree)
            "📁 $name"
        } else {
            defaultDir(context).absolutePath
        }
    }

    /**
     * Creates (or re-uses for resume) the target file and returns its URI.
     * A fresh start deletes any earlier partial file of the same name first.
     */
    /**
     * A real directory handle for a stored folder URI. fromSingleUri yields a
     * SingleDocumentFile that cannot create files or list children - it throws
     * UnsupportedOperationException - so the folder is looked up as a child
     * of the current tree instead, which gives a fully functional one.
     */
    private fun folderDoc(context: Context, folderUriString: String): DocumentFile? {
        val tree = validTree(context) ?: return null
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(tree.uri) }.getOrNull()
            ?: return null
        val docId = runCatching {
            DocumentsContract.getDocumentId(Uri.parse(folderUriString))
        }.getOrNull() ?: return null
        if (!treeHolds(treeId, docId)) return null
        // Built from the tree and the document id: no listing, so a folder that is not a
        // direct child of the root still resolves, and a URI normalisation difference
        // cannot turn a real folder into "no folder".
        val docUri = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(tree.uri, docId)
        }.getOrNull() ?: return null
        return DocumentFile.fromSingleUri(context, docUri)
    }

    /** Creates [fileName] inside the stored folder and returns its URI. Null on failure. */
    fun createFileInFolder(
        context: Context,
        folderUriString: String,
        fileName: String,
        mime: String,
    ): String? = createFinalDocument(context, folderUriString, fileName, mime)

    /** Why a target file could not be made, so the screen can say which one it was. */
    enum class TargetFailure { NO_FOLDER, NO_SPACE, CREATE_REFUSED }

    data class TargetFile(
        val uri: String? = null,
        val failure: TargetFailure? = null,
        /** The incomplete name the file was created under, empty when it was not one. */
        val partName: String = "",
    )

    /**
     * Creates (or re-uses for resume) the target file.
     *
     * A fresh start removes any earlier partial file of the same name first. If the
     * provider still refuses to create the document - a leftover of the same name it
     * will not overwrite, or a display name it dislikes - it retries with a
     * disambiguated name and then with a short generated one, and only then reports
     * failure. This is the step that used to end as the single message "Cannot create
     * the target file" on episodes that had a stale partial file behind them.
     */
    fun ensureTarget(context: Context, download: DownloadStore.Download, fresh: Boolean): TargetFile {
        // No document is created here any more. A half file in his folder is both the
        // thing that broke creation (a ".part" name against a video mime is refused by
        // the MediaStore-backed provider) and a half file he can see. The bytes are
        // assembled in private storage and the real file appears once, finished.
        // A chosen folder that cannot be used is an error, not a reason to save elsewhere.
        if (AppPrefs.downloadTreeUri(context) != null && validTree(context) == null) {
            return TargetFile(failure = TargetFailure.NO_FOLDER)
        }
        val folderUri = folderFor(context, download)
            ?: return TargetFile(failure = TargetFailure.NO_FOLDER)
        val free = freeBytes(context)
        if (free in 0 until MIN_FREE_BYTES) return TargetFile(failure = TargetFailure.NO_SPACE)
        return TargetFile(uri = folderUri)
    }

    /**
     * The folder this download writes into, validated under the current tree by document
     * id. A folder recorded under a tree we no longer hold is ignored and resolved again.
     */
    fun folderFor(context: Context, download: DownloadStore.Download): String? {
        val stored = download.folderUri
        if (stored != null && stored.startsWith("content://")) {
            val tree = validTree(context)
            val treeId = tree?.let {
                runCatching { DocumentsContract.getTreeDocumentId(it.uri) }.getOrNull()
            }
            val docId = runCatching {
                DocumentsContract.getDocumentId(Uri.parse(stored))
            }.getOrNull()
            if (tree != null && treeId != null && docId != null && treeHolds(treeId, docId)) {
                val docUri = runCatching {
                    DocumentsContract.buildDocumentUriUsingTree(tree.uri, docId)
                }.getOrNull()
                if (docUri != null &&
                    DocumentFile.fromSingleUri(context, docUri)?.exists() == true
                ) {
                    return docUri.toString()
                }
            }
        } else if (stored != null && folderExists(context, stored)) {
            return stored
        }
        return resolveFolder(context, download)
    }

    /**
     * Creates the finished file in his folder under its real name and mime. Null when the
     * provider refuses it.
     */
    fun createFinalDocument(
        context: Context,
        folderUri: String,
        fileName: String,
        mime: String,
    ): String? {
        if (folderUri.startsWith("content://")) {
            val tree = validTree(context) ?: return null
            val docId = runCatching {
                DocumentsContract.getDocumentId(Uri.parse(folderUri))
            }.getOrNull() ?: return null
            val parent = runCatching {
                DocumentsContract.buildDocumentUriUsingTree(tree.uri, docId)
            }.getOrNull() ?: return null
            return runCatching {
                DocumentsContract.createDocument(
                    context.contentResolver,
                    parent,
                    mime,
                    fileName,
                )
            }.onFailure {
                Log.w("DownloadStore", "createDocument($fileName) refused in $folderUri", it)
            }.getOrNull()?.toString()
        }
        val dir = File(Uri.parse(folderUri).path ?: return null)
        if (!dir.exists() && !dir.mkdirs()) return null
        val file = File(dir, fileName)
        if (file.exists() && !file.delete()) return null
        return Uri.fromFile(file).toString()
    }

    /**
     * Whether a file that is still downloading can be played from what is on disk. Reads
     * only the box headers, so it is safe to call for a content:// document as well.
     */
    fun playableWhileDownloading(context: Context, download: DownloadStore.Download): Boolean {
        if (download.state == DownloadStore.STATE_DONE) return true
        val uriString = download.fileUri ?: return false
        val boxes = runCatching {
            if (uriString.startsWith("content://")) {
                context.contentResolver.openInputStream(Uri.parse(uriString))?.use { stream ->
                    com.kodastream.app.downloads.readTopLevelBoxTypes(stream)
                }.orEmpty()
            } else {
                val path = Uri.parse(uriString).path ?: return@runCatching emptyList()
                com.kodastream.app.downloads.readTopLevelBoxTypes(File(path))
            }
        }.getOrDefault(emptyList())
        return com.kodastream.app.downloads.progressivePlaybackSupported(
            fileName = download.fileName,
            complete = false,
            boxes = boxes,
        )
    }

    /**
     * The name a download is written under while it is incomplete: "episode.mp4" becomes
     * "episode.part.mp4". Nothing half-written is ever visible under the name it will keep.
     */
    fun partDisplayName(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot <= 0) "$fileName.part" else fileName.substring(0, dot) + ".part" + fileName.substring(dot)
    }

    /**
     * Renames a finished download from its part name to the name it keeps, and points the
     * record at the renamed file. Returns the uri now in use, or null when there was
     * nothing to rename or the provider refused - in which case the bytes stay exactly
     * where they are under the part name, playable, and are never deleted for this.
     */
    fun finalizeTarget(context: Context, download: DownloadStore.Download?): String? {
        if (download == null) return null
        val uriString = download.fileUri ?: return null
        if (download.partName.isBlank()) return null
        if (displayName(context, uriString) == download.fileName) {
            DownloadStore.update(context, download.id) { d -> d.copy(partName = "") }
            return uriString
        }
        val renamed = runCatching {
            if (uriString.startsWith("content://")) {
                val doc = DocumentFile.fromSingleUri(context, Uri.parse(uriString))
                if (doc != null && doc.renameTo(download.fileName)) uriString else null
            } else {
                val source = File(Uri.parse(uriString).path ?: return@runCatching null)
                val destination = File(source.parentFile, download.fileName)
                if (source.renameTo(destination)) Uri.fromFile(destination).toString() else null
            }
        }.getOrNull()
        if (renamed == null) {
            // The provider will not rename it. Keep the file, stop retrying on every pump.
            DownloadStore.update(context, download.id) { d -> d.copy(partName = "") }
            return null
        }
        DownloadStore.update(context, download.id) { d ->
            d.copy(fileUri = renamed, partName = "")
        }
        return renamed
    }

    /** A name that fits any filesystem: season/episode plus a short hash, no long title. */
    private fun shortTargetName(download: DownloadStore.Download, extension: String): String {
        val tag = if (download.season != null || download.episode != null) {
            "S%02dE%02d".format(download.season ?: 1, download.episode ?: 1)
        } else {
            "video"
        }
        val hash = Integer.toHexString(download.id.hashCode()).take(6)
        return if (extension.isBlank()) "$tag-$hash" else "$tag-$hash.$extension"
    }

    // ---- one folder per title ----

    private fun sanitizeFilePart(name: String): String =
        name.replace(Regex("[\\/:*?\"<>|]"), " ")
            .trim()
            .trimEnd('.')
            .trim()
            .take(100)
            .ifBlank { "Video" }

    /** The folder name of a title: episodes share the series title, movies carry their year. */
    fun titleFolderName(download: DownloadStore.Download): String {
        val clean = sanitizeFilePart(download.title)
        return if (download.season == null && download.episode == null && download.year != null) {
            "$clean (${download.year})"
        } else {
            clean
        }
    }

    /**
     * The folder this title's files live in, stable across downloads and
     * restarts: the record's own folder first, then a sibling episode's,
     * then a fresh folder whose name no other title - and nothing the app
     * did not create - is already using. The URI is stored on the record,
     * so later episodes never recompute it, wherever the setting points.
     */
    fun resolveFolder(context: Context, download: DownloadStore.Download): String? {
        val records = DownloadStore.current(context)
        val titleId = "${download.apiName}|${download.url}"

        // This title already owns a folder - reuse it wherever it lives.
        val owned = download.folderUri
            ?: records.firstOrNull { "${it.apiName}|${it.url}" == titleId && it.folderUri != null }?.folderUri
        if (owned != null && folderExists(context, owned)) return owned

        val base = titleFolderName(download)
        val tree = validTree(context)
        if (tree == null && AppPrefs.downloadTreeUri(context) != null) return null
        var candidate = base
        var step = 0
        while (step < 12) {
            if (findChildFolder(context, tree, candidate) == null) {
                return createChildFolder(context, tree, candidate)
            }
            // A folder of this name exists but this title does not own it
            // (owned folders were reused above): disambiguate - year, then
            // source name, then a counter.
            candidate = when (step) {
                0 ->
                    if (download.year != null && !base.endsWith(" (${download.year})")) {
                        "$base (${download.year})"
                    } else {
                        "$base (${download.apiName})"
                    }

                1 -> "$base (${download.apiName})"
                else -> "$base (${step - 1})"
            }
            step++
        }
        return createChildFolder(context, tree, "$base ${System.currentTimeMillis()}")
    }

    private fun findChildFolder(context: Context, tree: DocumentFile?, name: String): String? {
        if (tree != null) return tree.findFile(name)?.uri?.toString()
        val folder = File(defaultDir(context), name)
        return if (folder.exists()) Uri.fromFile(folder).toString() else null
    }

    private fun createChildFolder(context: Context, tree: DocumentFile?, name: String): String? {
        if (tree != null) return tree.createDirectory(name)?.uri?.toString()
        val folder = File(defaultDir(context), name)
        if (!folder.exists() && !folder.mkdirs()) return null
        return Uri.fromFile(folder).toString()
    }

    fun folderExists(context: Context, uriString: String): Boolean = when {
        uriString.startsWith("content://") ->
            DocumentFile.fromSingleUri(context, Uri.parse(uriString))?.exists() == true
        uriString.startsWith("file://") -> File(Uri.parse(uriString).path!!).exists()
        else -> false
    }

    /** Deletes the folder when nothing is left in it - never throws. */
    fun deleteFolderIfEmpty(context: Context, uriString: String?): Boolean {
        if (uriString == null || !folderExists(context, uriString)) return false
        return try {
            val isEmpty = when {
                uriString.startsWith("content://") ->
                    folderDoc(context, uriString)?.listFiles()?.isEmpty() == true
                uriString.startsWith("file://") ->
                    File(Uri.parse(uriString).path!!).listFiles().isNullOrEmpty()
                else -> return false
            }
            isEmpty && delete(context, uriString)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Deletes a whole title folder, but only when every file inside belongs
     * to our own records - anything the app did not create stays untouched.
     */
    fun deleteTitleFolder(context: Context, folderUri: String?, ourFiles: Set<String>): Boolean {
        if (folderUri == null || !folderExists(context, folderUri)) return false
        return try {
            val childUris: List<String> = when {
                folderUri.startsWith("content://") ->
                    folderDoc(context, folderUri)?.listFiles()
                        ?.mapNotNull { it.uri?.toString() }
                        ?: return delete(context, folderUri)

                folderUri.startsWith("file://") ->
                    File(Uri.parse(folderUri).path!!).listFiles()
                        ?.map { Uri.fromFile(it).toString() }
                        ?: return delete(context, folderUri)

                else -> return delete(context, folderUri)
            }
            // Foreign files present: remove only ours and keep the folder.
            if (childUris.any { it !in ourFiles }) {
                childUris.filter { it in ourFiles }.forEach { delete(context, it) }
                return false
            }
            delete(context, folderUri)
        } catch (_: Throwable) {
            false
        }
    }

    fun exists(context: Context, uriString: String): Boolean = try {
        when {
            uriString.startsWith("content://") ->
                DocumentFile.fromSingleUri(context, Uri.parse(uriString))?.exists() == true
            uriString.startsWith("file://") -> File(Uri.parse(uriString).path!!).exists()
            else -> false
        }
    } catch (_: Throwable) {
        false
    }

    // ---- trash ----
    //
    // A delete moves the file into a folder instead of unlinking it, so a stray
    // press can be undone. The folder sits inside the tree he picked, where a file
    // manager can see it; without a picked tree it lives beside the default folder
    // and only the app can reach it, which the screen says out loud.

    /** One file waiting in the trash, with everything needed to put it back. */
    data class TrashEntry(
        /** The name the file has inside the trash, which may carry a "(2)" suffix. */
        val name: String = "",
        /** The name it had in the downloads folder, used when it is put back. */
        val originalName: String = "",
        val sizeBytes: Long = 0L,
        val deletedAt: Long = 0L,
        val originalFileUri: String? = null,
        val originalFolderUri: String? = null,
        val trashUri: String = "",
        /** The Download record, serialised, so a restore returns it exactly as it was. */
        val recordJson: String? = null,
    )

    private const val TRASH_KEY = "downloads_trash_v1"
    private const val TRASH_FOLDER = "KodaStream Trash"

    /** Seven days, as promised. Nothing purges sooner on its own. */
    const val TRASH_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L

    fun trashEntries(context: Context): List<TrashEntry> =
        context.getKey<Array<TrashEntry>>(TRASH_KEY)?.toList() ?: emptyList()

    private fun saveTrash(context: Context, entries: List<TrashEntry>) {
        context.setKey(TRASH_KEY, entries.toTypedArray())
    }

    fun trashSizeBytes(context: Context): Long = trashEntries(context).sumOf { it.sizeBytes }

    /** The trash folder, created on demand. Null only when storage refuses. */
    fun trashFolder(context: Context): String? {
        val tree = validTree(context)
        if (tree != null) {
            val existing = tree.listFiles().firstOrNull { it.isDirectory && it.name == TRASH_FOLDER }
            if (existing != null) return existing.uri.toString()
            return tree.createDirectory(TRASH_FOLDER)?.uri?.toString()
        }
        val dir = File(defaultDir(context), "Trash")
        if (!dir.exists() && !dir.mkdirs()) return null
        return Uri.fromFile(dir).toString()
    }

    /** True when the trash is somewhere a file manager can see it. */
    fun trashIsVisible(context: Context): Boolean = validTree(context) != null

    /**
     * Moves [download]'s file into the trash and returns its entry, or null when
     * nothing moved. The source file is only ever removed after the copy is
     * verified: a failed move leaves the original exactly where it was.
     */
    fun moveToTrash(context: Context, download: DownloadStore.Download, recordJson: String?): TrashEntry? {
        val fileUri = download.fileUri ?: return null
        if (!exists(context, fileUri)) return null
        val folder = trashFolder(context) ?: return null
        val size = fileLength(context, fileUri)
        val name = download.fileName.ifBlank { "download" }
        val movedUri = moveFile(context, fileUri, download.folderUri, folder, name) ?: return null
        val entry = TrashEntry(
            // The trash may have renamed it to dodge a duplicate; that is the name to
            // look for later, while the original is the one it goes back under.
            name = displayName(context, movedUri) ?: name,
            originalName = name,
            sizeBytes = size,
            deletedAt = System.currentTimeMillis(),
            originalFileUri = fileUri,
            originalFolderUri = download.folderUri,
            trashUri = movedUri,
            recordJson = recordJson,
        )
        saveTrash(context, trashEntries(context) + entry)
        return entry
    }

    /**
     * A same-provider move when the provider supports it, otherwise a verified copy
     * followed by a delete of the source. Any failure before the copy is complete
     * leaves the source untouched.
     */
    private fun moveFile(
        context: Context,
        fileUri: String,
        sourceFolderUri: String?,
        targetFolderUri: String,
        name: String,
    ): String? {
        // Never land on a name the folder already holds. A rename over an existing file
        // loses it, and the trash would then hold two entries pointing at one file.
        // "episode.mp4" becomes "episode (2).mp4" instead.
        val safeName = uniqueFileName(name, folderChildNames(context, targetFolderUri))
        if (fileUri.startsWith("content://") && targetFolderUri.startsWith("content://")) {
            val source = Uri.parse(fileUri)
            val parent = sourceFolderUri?.let { Uri.parse(it) }
            val target = Uri.parse(targetFolderUri)
            if (parent != null) {
                val moved = runCatching {
                    DocumentsContract.moveDocument(context.contentResolver, source, parent, target)
                }.getOrNull()
                if (moved != null) return moved.toString()
            }
            // Copy into the trash, verify the byte count, and only then delete.
            val folder = folderDoc(context, targetFolderUri) ?: return null
            val created = folder.createFile("application/octet-stream", safeName) ?: return null
            val copied = runCatching {
                context.contentResolver.openInputStream(source)?.use { input ->
                    context.contentResolver.openOutputStream(created.uri)?.use { output ->
                        input.copyTo(output)
                    }
                }
                fileLength(context, created.uri.toString())
            }.getOrNull() ?: return null
            val original = fileLength(context, fileUri)
            if (copied <= 0L || (original > 0L && copied < original)) {
                // Incomplete copy: keep the source, drop the bad copy.
                runCatching { created.delete() }
                return null
            }
            if (!delete(context, fileUri)) {
                // The source would not go: keep it and drop the copy rather than
                // leaving two files behind and a record pointing at neither.
                runCatching { created.delete() }
                return null
            }
            return created.uri.toString()
        }
        // Plain file paths: a rename inside the same volume is instant.
        val source = File(Uri.parse(fileUri).path ?: return null)
        val dir = File(Uri.parse(targetFolderUri).path ?: return null)
        if (!dir.exists() && !dir.mkdirs()) return null
        val destination = File(dir, safeName)
        if (source.renameTo(destination)) return Uri.fromFile(destination).toString()
        return null
    }

    /** Puts a trashed file back where it came from. Null when it could not be restored. */
    fun restoreFromTrash(context: Context, entry: TrashEntry): String? {
        val target = entry.originalFolderUri?.takeIf { folderExists(context, it) }
            ?: validTree(context)?.uri?.toString()
            ?: return null
        return moveFile(
            context,
            entry.trashUri,
            null,
            target,
            entry.originalName.ifBlank { entry.name },
        )
    }

    /** The name a file actually has at [uriString], or null when it cannot be read. */
    fun displayName(context: Context, uriString: String): String? = runCatching {
        if (uriString.startsWith("content://")) {
            DocumentFile.fromSingleUri(context, Uri.parse(uriString))?.name
        } else {
            File(Uri.parse(uriString).path ?: "").name
        }
    }.getOrNull()

    /** The names a folder already holds, so a move cannot land on top of one. */
    private fun folderChildNames(context: Context, folderUri: String): Set<String> = runCatching {
        if (folderUri.startsWith("content://")) {
            DocumentFile.fromTreeUri(context, Uri.parse(folderUri))
                ?.listFiles()
                ?.mapNotNull { it.name }
                ?.toSet()
                .orEmpty()
        } else {
            File(Uri.parse(folderUri).path ?: "").list()?.toSet().orEmpty()
        }
    }.getOrDefault(emptySet())

    /** Drops one entry from the list. Does not touch the file. */
    fun forgetTrashEntry(context: Context, entry: TrashEntry) {
        saveTrash(context, trashEntries(context).filterNot { it.trashUri == entry.trashUri })
    }

    /** Deletes the trashed file for good and forgets it. */
    fun purgeTrashEntry(context: Context, entry: TrashEntry) {
        delete(context, entry.trashUri)
        forgetTrashEntry(context, entry)
    }

    /**
     * Removes files that have sat in the trash longer than the retention window.
     * Returns how many went. Nothing newer is ever removed here, whatever the size.
     */
    fun purgeExpiredTrash(context: Context, now: Long = System.currentTimeMillis()): Int {
        val entries = trashEntries(context)
        val expired = expiredTrash(entries, now)
        if (expired.isEmpty()) return 0
        expired.forEach { delete(context, it.trashUri) }
        saveTrash(context, entries - expired.toSet())
        return expired.size
    }

    fun fileLength(context: Context, uriString: String): Long = when {
        uriString.startsWith("content://") ->
            DocumentFile.fromSingleUri(context, Uri.parse(uriString))?.length() ?: 0
        uriString.startsWith("file://") -> File(Uri.parse(uriString).path!!).length()
        else -> 0
    }

    /**
     * Cuts the file back to [length] bytes. Used on resume to drop a partially
     * written HLS segment that the saved index does not account for.
     */
    fun truncate(context: Context, uriString: String, length: Long) {
        val target = length.coerceAtLeast(0L)
        when {
            uriString.startsWith("content://") -> {
                val pfd = context.contentResolver.openFileDescriptor(Uri.parse(uriString), "rw") ?: return
                try {
                    // The stream must not be closed here: that would close the
                    // descriptor the parcel owns. Closing the parcel ends both.
                    FileOutputStream(pfd.fileDescriptor).channel.truncate(target)
                } finally {
                    pfd.close()
                }
            }

            uriString.startsWith("file://") -> {
                RandomAccessFile(File(Uri.parse(uriString).path!!), "rw").use { it.setLength(target) }
            }
        }
    }

    fun openOutput(context: Context, uriString: String, append: Boolean): OutputStream = when {
        uriString.startsWith("content://") ->
            context.contentResolver.openOutputStream(Uri.parse(uriString), if (append) "wa" else "wt")
                ?: throw java.io.IOException("Cannot open $uriString")
        uriString.startsWith("file://") ->
            File(Uri.parse(uriString).path!!).outputStream(append)
        else -> throw java.io.IOException("Not a file URI: $uriString")
    }

    private fun File.outputStream(append: Boolean): OutputStream =
        if (append) java.io.FileOutputStream(this, true) else java.io.FileOutputStream(this)

    /** Never throws: the UI calls this on the main thread. */
    fun delete(context: Context, uriString: String?): Boolean {
        if (uriString == null) return false
        return try {
            when {
                uriString.startsWith("content://") ->
                    DocumentFile.fromSingleUri(context, Uri.parse(uriString))?.delete() == true
                uriString.startsWith("file://") -> File(Uri.parse(uriString).path!!).delete()
                else -> false
            }
        } catch (_: Throwable) {
            false
        }
    }

    /** Best-effort free space at the download location. Returns -1L when unknown. */
    fun freeBytes(context: Context): Long = try {
        val treeUri = AppPrefs.downloadTreeUri(context)
        if (treeUri == null) {
            defaultDir(context).usableSpace
        } else {
            freeBytesForTree(context, treeUri)
        }
    } catch (_: Throwable) {
        -1L
    }

    private fun freeBytesForTree(context: Context, treeUriString: String): Long = try {
        val uri = Uri.parse(treeUriString)
        val docId = try {
            DocumentsContract.getTreeDocumentId(uri)
        } catch (_: Throwable) {
            null
        }

        val volumeId = docId?.substringBefore(':')

        if (volumeId.equals("primary", ignoreCase = true)) {
            try {
                @Suppress("DEPRECATION")
                val primaryDir = Environment.getExternalStorageDirectory()
                StatFs(primaryDir.path).availableBytes
            } catch (_: Throwable) {
                queryStorageManager(context, volumeId)
            }
        } else {
            queryStorageManager(context, volumeId)
        }
    } catch (_: Throwable) {
        -1L
    }

    private fun queryStorageManager(context: Context, volumeId: String?): Long = try {
        val sm = context.getSystemService(StorageManager::class.java)
        if (sm == null) {
            -1L
        } else if (volumeId.equals("primary", ignoreCase = true)) {
            sm.getAllocatableBytes(StorageManager.UUID_DEFAULT)
        } else if (!volumeId.isNullOrBlank()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val volume = sm.storageVolumes.firstOrNull { it.uuid.equals(volumeId, ignoreCase = true) }
                val dir = volume?.directory
                if (dir != null) {
                    try {
                        val uuid = sm.getUuidForPath(dir)
                        sm.getAllocatableBytes(uuid)
                    } catch (_: Throwable) {
                        StatFs(dir.path).availableBytes
                    }
                } else {
                    fallbackVolumeBytes(context, sm, volumeId)
                }
            } else {
                fallbackVolumeBytes(context, sm, volumeId)
            }
        } else {
            -1L
        }
    } catch (_: Throwable) {
        -1L
    }

    private fun fallbackVolumeBytes(context: Context, sm: StorageManager, volumeId: String): Long = try {
        val targetFile = context.getExternalFilesDirs(null).firstOrNull { file ->
            file != null && (
                sm.getStorageVolume(file)?.uuid.equals(volumeId, ignoreCase = true) ||
                file.absolutePath.contains(volumeId, ignoreCase = true)
            )
        }
        if (targetFile != null) {
            try {
                val uuid = sm.getUuidForPath(targetFile)
                sm.getAllocatableBytes(uuid)
            } catch (_: Throwable) {
                StatFs(targetFile.path).availableBytes
            }
        } else {
            -1L
        }
    } catch (_: Throwable) {
        -1L
    }

    /** Pure decision logic: returns true when free space is known and insufficient. */
    fun shouldBlockForSpace(freeBytes: Long, remainingBytes: Long): Boolean =
        freeBytes in 0 until remainingBytes
}

/**
 * A name that is free in the folder it is going into: "episode.mp4" becomes
 * "episode (2).mp4" when that name is taken. Pure, so the rule can be tested
 * without a device. A move must never land on an existing file, because a rename
 * over one loses it.
 */
internal fun uniqueFileName(name: String, taken: Set<String>): String {
    if (name.isEmpty()) return name
    if (name !in taken) return name
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val extension = if (dot > 0) name.substring(dot) else ""
    var suffix = 2
    while ("$base ($suffix)$extension" in taken) suffix++
    return "$base ($suffix)$extension"
}

/**
 * The entries old enough to go. Pure, so the retention rule can be tested without
 * a device: nothing inside the window is ever returned, whatever the trash size.
 */
internal fun expiredTrash(
    entries: List<DownloadLocations.TrashEntry>,
    now: Long,
): List<DownloadLocations.TrashEntry> =
    entries.filter { it.deletedAt > 0L && now - it.deletedAt > DownloadLocations.TRASH_RETENTION_MS }
