package com.kodastream.app.downloads

import org.json.JSONObject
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

    fun partFile(id: String): File = File(dir, "${fileKey(id)}.part")

    fun stateFile(id: String): File = File(dir, "${fileKey(id)}.json")

    fun read(id: String): StageState? {
        val file = stateFile(id)
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText())
            StageState(
                bytes = json.optLong("bytes"),
                pieces = json.optInt("pieces"),
                pieceSize = json.optLong("pieceSize"),
                total = json.optLong("total"),
                hlsSegment = json.optInt("hlsSegment"),
                playlistKey = json.optString("playlistKey"),
                etag = json.optString("etag"),
                lastModified = json.optString("lastModified"),
                updatedAt = json.optLong("updatedAt"),
            )
        }.getOrNull()
    }

    /** Writes the state atomically. Returns false when it could not be persisted. */
    fun write(id: String, state: StageState): Boolean {
        if (!dir.exists() && !dir.mkdirs()) return false
        val target = stateFile(id)
        val temp = File(dir, "${target.name}.tmp")
        val json = JSONObject()
            .put("bytes", state.bytes)
            .put("pieces", state.pieces)
            .put("pieceSize", state.pieceSize)
            .put("total", state.total)
            .put("hlsSegment", state.hlsSegment)
            .put("playlistKey", state.playlistKey)
            .put("etag", state.etag)
            .put("lastModified", state.lastModified)
            .put("updatedAt", state.updatedAt)
        return runCatching {
            temp.outputStream().use { out ->
                out.write(json.toString().toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(target)) {
                // A provider that refuses the rename still must not lose the state.
                target.writeText(json.toString())
                temp.delete()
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
