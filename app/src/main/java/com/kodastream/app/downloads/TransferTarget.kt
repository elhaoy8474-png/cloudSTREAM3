package com.kodastream.app.downloads

import android.content.Context
import com.kodastream.app.data.DownloadLocations
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Where a download's bytes are being written.
 *
 * The engine used to talk to the SAF document directly, which is append-only: it cannot be
 * truncated, seeked or hashed, so a torn tail could never be repaired and the file could
 * never be verified before it was given its real name. Both transfer paths now write
 * through this interface instead, so the same code can assemble the file in private
 * storage and publish it to the folder when it is complete and verified.
 */
internal interface TransferTarget {
    val length: Long
    fun open(append: Boolean): OutputStream
    fun truncate(to: Long)
    fun delete()
}

/** The user's folder, through the document provider. Append-only, as it has always been. */
internal class SafTarget(
    private val context: Context,
    private val uri: String,
) : TransferTarget {
    override val length: Long get() = DownloadLocations.fileLength(context, uri)

    override fun open(append: Boolean): OutputStream = DownloadLocations.openOutput(context, uri, append)

    override fun truncate(to: Long) = DownloadLocations.truncate(context, uri, to)

    override fun delete() {
        DownloadLocations.delete(context, uri)
    }
}

/**
 * A plain file in the app's own storage: seekable, truncatable and hashable, which is what
 * makes exact resume and a real verification possible before anything reaches the folder.
 */
internal class StagedTarget(val file: File) : TransferTarget {
    override val length: Long get() = if (file.isFile) file.length() else 0L

    override fun open(append: Boolean): OutputStream {
        // The folder has to exist before the stream is opened, not after: FileOutputStream
        // creates the file and fails with ENOENT when its folder is missing, and this is
        // the first thing a download does with a staged file. A previous build can also
        // leave a plain file where the folder belongs, so that is cleared out of the way.
        file.parentFile?.let { parent ->
            if (!parent.isDirectory) {
                if (parent.isFile) parent.delete()
                parent.mkdirs()
            }
        }
        return FileOutputStream(file, append)
    }

    override fun truncate(to: Long) {
        if (!file.isFile) return
        RandomAccessFile(file, "rw").use { if (it.length() > to) it.setLength(to) }
    }

    override fun delete() {
        file.delete()
    }
}
