package com.kodastream.app.downloads

import java.io.File

/**
 * The staged segments of one HLS download, kept between runs.
 *
 * The committed resume point only moves on a clock, so a process death used to throw
 * away every segment that had already been fetched but not yet appended. The stage
 * directory is the record of those: a file named `<index>.part` exists only once that
 * segment is complete on disk, because the fetch writes `<index>.part.tmp` and renames
 * it when the last byte is written. A resume therefore starts at the first segment that
 * is missing from the directory instead of re-fetching everything after the commit point.
 *
 * The playlist key is written beside them: a different playlist means the numbers mean
 * something else, and the leftovers are dropped rather than spliced into a new stream.
 */
internal object HlsStage {
    private const val MARKER = "playlist.key"

    /** Creates the directory and keeps or clears the staged files according to [playlistKey]. */
    fun reopen(dir: File, playlistKey: String) {
        val marker = File(dir, MARKER)
        val previous = if (marker.isFile) runCatching { marker.readText() }.getOrDefault("") else ""
        if (previous != playlistKey) {
            dir.deleteRecursively()
        }
        if (!dir.exists() && !dir.mkdirs()) return
        runCatching { marker.writeText(playlistKey) }
    }

    /** Drops staged files for segments that are already inside the target file. */
    fun dropBefore(dir: File, index: Int) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            val name = file.name
            if (name == MARKER) continue
            val segment = name.substringBefore('.').toIntOrNull() ?: continue
            if (segment < index) file.delete()
        }
    }

    /** The complete segment, present only after a fetch finished and renamed it. */
    fun stagedFile(dir: File, index: Int): File = File(dir, "$index.part")

    /** Where a fetch writes before it is allowed to call the segment complete. */
    fun tempFile(dir: File, index: Int): File = File(dir, "$index.part.tmp")

    fun hasStaged(dir: File, index: Int): Boolean {
        val file = stagedFile(dir, index)
        return file.isFile && file.length() > 0L
    }

    /** Publishes a finished fetch. False means the file could not be put in place. */
    fun markStaged(temp: File, staged: File): Boolean {
        if (temp.renameTo(staged)) return true
        // A rename can fail across a provider that does not support it: copy, then drop.
        val copied = runCatching {
            temp.inputStream().use { input -> staged.outputStream().use { output -> input.copyTo(output) } }
        }.isSuccess
        temp.delete()
        return copied && staged.length() > 0L
    }

    fun clear(dir: File) {
        dir.deleteRecursively()
    }
}
