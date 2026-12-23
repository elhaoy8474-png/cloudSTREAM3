package com.kodastream.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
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
        val receivedBytes: Long = 0,
        val totalBytes: Long = 0,
        /** Where an interrupted HLS download continues from. */
        val hlsSegment: Int = 0,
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

    @Volatile
    private var appContext: Context? = null

    // Serialization of the download list happens here, never on the main thread.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val debouncer = Debouncer(delayMs = 2_000L, maxDelayMs = 2_000L, scope = scope) {
        val list = _entries.value.orEmpty()
        appContext?.let { ctx ->
            ctx.setKey(STORE_KEY, list)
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
            if (current(context).any { it.id == download.id }) return false
            publish(context, (listOf(download) + current(context)).take(MAX_ENTRIES))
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
        scope.launch { context.setKey(STORE_KEY, next) }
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
        val tree = DocumentFile.fromTreeUri(context, Uri.parse(uri))
        if (tree == null || !tree.canWrite()) {
            AppPrefs.setDownloadTreeUri(context, null)
            return null
        }
        return tree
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
        if (DocumentFile.fromTreeUri(context, uri)?.canWrite() != true) return false
        AppPrefs.setDownloadTreeUri(context, uri.toString())
        return true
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
        val target = Uri.parse(folderUriString)
        return tree.listFiles().firstOrNull { it.uri == target }
    }

    /** Creates [fileName] inside the stored folder and returns its URI. Null on failure. */
    fun createFileInFolder(
        context: Context,
        folderUriString: String,
        fileName: String,
        mime: String,
    ): String? {
        if (folderUriString.startsWith("content://")) {
            val folder = folderDoc(context, folderUriString) ?: return null
            val doc = folder.createFile(mime, fileName.substringBeforeLast('.')) ?: return null
            return doc.uri.toString()
        }
        val dir = File(Uri.parse(folderUriString).path!!)
        if (!dir.exists() && !dir.mkdirs()) return null
        return Uri.fromFile(File(dir, fileName)).toString()
    }

    /** Why a target file could not be made, so the screen can say which one it was. */
    enum class TargetFailure { NO_FOLDER, NO_SPACE, CREATE_REFUSED }

    data class TargetFile(val uri: String? = null, val failure: TargetFailure? = null)

    /** Free bytes on the volume the downloads land on, or -1 when it cannot be read. */
    private fun freeBytes(context: Context): Long = try {
        val anchor = defaultDir(context)
        var dir: File? = anchor
        while (dir != null && !dir.exists()) dir = dir.parentFile
        if (dir == null) -1L else StatFs(dir.absolutePath).availableBytes
    } catch (_: Throwable) {
        -1L
    }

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
        // Resuming: the record already points at a file that still exists.
        if (!fresh) {
            download.fileUri?.let { uri ->
                if (exists(context, uri)) return TargetFile(uri)
            }
        }

        val folderUri = download.folderUri ?: resolveFolder(context, download)
            ?: return TargetFile(failure = TargetFailure.NO_FOLDER)

        val free = freeBytes(context)
        if (free in 0 until MIN_FREE_BYTES) return TargetFile(failure = TargetFailure.NO_SPACE)

        val mime = if (download.isHls) "video/mp2t" else "video/mp4"
        val baseName = download.fileName.substringBeforeLast('.').take(120)
        val extension = download.fileName.substringAfterLast('.', "")

        if (folderUri.startsWith("content://")) {
            val folder = folderDoc(context, folderUri) ?: return TargetFile(failure = TargetFailure.NO_FOLDER)
            if (fresh) folder.findFile(download.fileName)?.delete()
            // Three tries, cheapest first: the plain name, then a disambiguated one,
            // then a short generated one that no provider can object to.
            val names = listOf(
                baseName,
                "$baseName (2)".take(120),
                shortTargetName(download, extension),
            )
            for (name in names) {
                val created = runCatching { folder.createFile(mime, name) }.getOrNull()
                if (created != null) return TargetFile(created.uri.toString())
            }
            return TargetFile(failure = TargetFailure.CREATE_REFUSED)
        }

        val folder = File(Uri.parse(folderUri).path ?: return TargetFile(failure = TargetFailure.NO_FOLDER))
        if (!folder.exists() && !folder.mkdirs()) return TargetFile(failure = TargetFailure.NO_FOLDER)
        if (!folder.canWrite()) return TargetFile(failure = TargetFailure.NO_FOLDER)
        if (fresh) File(folder, download.fileName).delete()
        return TargetFile(Uri.fromFile(File(folder, download.fileName)).toString())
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
