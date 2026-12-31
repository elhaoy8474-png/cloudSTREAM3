package com.kodastream.app.downloads

import java.io.File

/**
 * What a download has durably on disk in private staging.
 *
 * The SAF target is append-only and cannot be truncated, so a torn tail there can never be
 * repaired - which is why the file is assembled here first, in app-private storage where a
 * plain File can be seeked, truncated and hashed. This is the record that makes a kill
 * resume exactly: [bytes] is only advanced after the bytes are flushed, so on restart the
 * part file is cut back to it and nothing is fetched twice.
 */
internal data class StageState(
    /** Bytes flushed to the part file. Everything past this is discarded on resume. */
    val bytes: Long = 0L,
    /** Contiguous pieces complete, for the multi-connection path. */
    val pieces: Int = 0,
    val pieceSize: Long = 0L,
    /** The size the host stated, 0 when it stated none. */
    val total: Long = 0L,
    /** Complete HLS segments appended, for the playlist path. */
    val hlsSegment: Int = 0,
    /** The playlist fingerprint those segments belong to. */
    val playlistKey: String = "",
    val etag: String = "",
    val lastModified: String = "",
    val updatedAt: Long = 0L,
)

/**
 * The part file and its state, written so a kill can never leave the two disagreeing.
 *
 * The state is written to a temporary file, flushed to the device and renamed over the old
 * one. A rename is atomic, so a reader either sees the previous state or the new one, never
 * half of either - and because the bytes are flushed before the state moves, the state is
 * always at or behind what the file really holds.
 */
internal class StageStore(private val dir: File) {

    /**
     * Makes sure the staging folder exists and is a folder.
     *
     * Everything a download writes lives in here, so this is checked before a transfer
     * starts rather than discovered as a failed open. A plain file left in the folder's
     * place by an earlier build is removed instead of failing every download forever.
     */
    fun ensureDir(): Boolean {
        if (dir.isDirectory) return true
        if (dir.isFile) dir.delete()
        return dir.mkdirs() || dir.isDirectory
    }

    fun partFile(id: String): File = File(dir, "dlpart-${fileKey(id)}.part")

    fun stateFile(id: String): File = File(dir, "${fileKey(id)}.json")

    fun read(id: String): StageState? {
        val file = stateFile(id)
        if (!file.isFile) return null
        return runCatching {
            val values = file.readLines()
                .mapNotNull { line ->
                    val at = line.indexOf('=')
                    if (at <= 0) null else line.substring(0, at) to line.substring(at + 1)
                }
                .toMap()
            StageState(
                bytes = values["bytes"]?.toLongOrNull() ?: return null,
                pieces = values["pieces"]?.toIntOrNull() ?: 0,
                pieceSize = values["pieceSize"]?.toLongOrNull() ?: 0L,
                total = values["total"]?.toLongOrNull() ?: 0L,
                hlsSegment = values["hlsSegment"]?.toIntOrNull() ?: 0,
                playlistKey = values["playlistKey"].orEmpty(),
                etag = values["etag"].orEmpty(),
                lastModified = values["lastModified"].orEmpty(),
                updatedAt = values["updatedAt"]?.toLongOrNull() ?: 0L,
            )
        }.getOrNull()
    }

    /** Writes the state atomically. Returns false when it could not be persisted. */
    fun write(id: String, state: StageState): Boolean {
        if (!ensureDir()) return false
        val target = stateFile(id)
        val temp = File(dir, "${target.name}.tmp")
        // A flat key=value file: no parser dependency, nothing to get wrong in a unit test,
        // and the whole thing is one short line per field.
        val body = buildString {
            append("bytes=").append(state.bytes).append('\n')
            append("pieces=").append(state.pieces).append('\n')
            append("pieceSize=").append(state.pieceSize).append('\n')
            append("total=").append(state.total).append('\n')
            append("hlsSegment=").append(state.hlsSegment).append('\n')
            append("playlistKey=").append(state.playlistKey).append('\n')
            append("etag=").append(state.etag).append('\n')
            append("lastModified=").append(state.lastModified).append('\n')
            append("updatedAt=").append(state.updatedAt).append('\n')
        }
        return runCatching {
            temp.outputStream().use { out ->
                out.write(body.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(target)) {
                // A rename that does not land means the state was not written. Reporting
                // success here would let the checkpoint move past bytes that were never
                // recorded, so the caller is told it failed instead.
                temp.delete()
                return@runCatching false
            }
            true
        }.getOrDefault(false)
    }

    /** Cuts the part file back to what the state says is durable. */
    fun alignToState(id: String, state: StageState): File {
        val part = partFile(id)
        if (part.isFile && part.length() > state.bytes) {
            java.io.RandomAccessFile(part, "rw").use { it.setLength(state.bytes) }
        }
        return part
    }

    fun clear(id: String) {
        partFile(id).delete()
        stateFile(id).delete()
        File(dir, "${stateFile(id).name}.tmp").delete()
    }

    private fun fileKey(id: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
}
