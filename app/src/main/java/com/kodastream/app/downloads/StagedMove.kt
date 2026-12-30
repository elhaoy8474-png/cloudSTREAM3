package com.kodastream.app.downloads

import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Whether there is room to assemble a download in private storage.
 *
 * Staging needs the whole file twice for a moment: the part file in private storage and the
 * copy in his folder. Checking only the download size would let the copy run the phone out
 * of space at the end, after hours of downloading, so the check demands the file plus a
 * cushion and refuses before anything starts rather than filling the device.
 */
internal object StageBudget {
    /** Room kept back so the rest of the phone keeps working while a file lands. */
    const val CUSHION_BYTES: Long = 512L * 1024 * 1024

    /**
     * True when [free] can hold [remaining] bytes twice plus the cushion. The part file in
     * private storage and the copy in his folder exist at the same time for as long as the
     * copy runs, so asking for the size once would approve a copy that fails at the end,
     * after the whole file was downloaded.
     */
    fun canStage(free: Long, remaining: Long): Boolean {
        if (remaining <= 0L) return free > CUSHION_BYTES
        val needed = neededFor(remaining)
        if (free <= needed) return false
        return free - needed >= CUSHION_BYTES
    }

    /** Room the two copies of [remaining] bytes need, without overflowing. */
    private fun neededFor(remaining: Long): Long =
        if (remaining > Long.MAX_VALUE / 2) Long.MAX_VALUE else remaining * 2

    /**
     * Why staging was refused, in the words the card shows. Null when it was not refused.
     */
    fun refusal(free: Long, remaining: Long): String? {
        if (canStage(free, remaining)) return null
        val need = neededFor(remaining)
        val total = if (need > Long.MAX_VALUE - CUSHION_BYTES) Long.MAX_VALUE else need + CUSHION_BYTES
        return "Needs ${megabytes(total)} free, the phone has ${megabytes(free)}"
    }

    private fun megabytes(bytes: Long): String {
        val mb = bytes / (1024L * 1024L)
        return if (mb >= 1024L) "${mb / 1024L} GB" else "$mb MB"
    }
}

/**
 * Moving a finished part file into his folder.
 *
 * The copy is verified against the byte count the part file really had before anything is
 * removed, and the staged file is only deleted after the copy is whole. A failed or short
 * copy leaves the staged file in place, so the download is still there to retry instead of
 * being lost with nothing to show for it.
 */
internal object StagedMove {

    sealed class Outcome {
        data class Published(val bytes: Long) : Outcome()
        data class Failed(val reason: String) : Outcome()
    }

    /**
     * Copies [source] into the stream [open] hands back and removes [source] only on success.
     *
     * [lengthOfTarget] is read after the copy: a stream that accepts bytes and drops them
     * would otherwise look like a complete file, so the copy is judged by what the folder
     * really holds, not by what we handed the stream.
     */
    fun publish(
        source: File,
        expected: Long,
        open: () -> OutputStream,
        lengthOfTarget: () -> Long,
    ): Outcome {
        if (!source.isFile) return Outcome.Failed("The staged file is gone")
        val length = source.length()
        if (expected > 0L && length != expected) {
            return Outcome.Failed("Staged file is $length bytes, expected $expected")
        }
        var written = 0L
        try {
            source.inputStream().use { input ->
                open().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                    }
                    output.flush()
                }
            }
        } catch (io: IOException) {
            // The copy is incomplete, so the staged file stays: nothing is deleted on a
            // failure, and the next attempt starts from a file that is still whole.
            return Outcome.Failed(io.message ?: "The copy failed")
        }
        if (written != length) {
            return Outcome.Failed("Copied $written of $length bytes")
        }
        val landed = runCatching { lengthOfTarget() }.getOrElse { return Outcome.Failed("The folder could not be read back") }
        if (landed != length) {
            return Outcome.Failed("The folder holds $landed of $length bytes")
        }
        if (!source.delete()) {
            // The copy is good; a staged file left behind costs space, not the download.
            return Outcome.Published(written)
        }
        return Outcome.Published(written)
    }
}
