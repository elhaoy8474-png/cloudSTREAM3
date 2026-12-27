package com.kodastream.app.downloads

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * Whether a file that is still being written can be handed to the player.
 *
 * An MP4 keeps its index in the `moov` box. If that box sits after the media data it only
 * exists once the download is complete, and a player given the partial file either fails
 * outright or plays a few seconds and stops. A file with `moov` before `mdat` plays and
 * seeks from the first bytes, which is what makes "watch it while it downloads" work at
 * all. HLS output is a transport stream: it is playable as it grows. Matroska keeps its
 * headers at the front too.
 *
 * The answer is deliberately conservative: when the boxes cannot be read, the file is
 * treated as not playable yet, and the screen says so instead of handing the player
 * something that looks fine and stalls.
 */
internal fun progressivePlaybackSupported(fileName: String, complete: Boolean, boxes: List<String>): Boolean {
    if (complete) return true
    return when (fileName.substringAfterLast('.', "").lowercase()) {
        "ts", "m2ts", "mkv", "webm" -> true
        "mp4", "m4v", "mov" -> moovBeforeMdat(boxes)
        else -> false
    }
}

/** True when `moov` is seen before `mdat`, which is what makes a partial MP4 playable. */
internal fun moovBeforeMdat(boxes: List<String>): Boolean {
    for (type in boxes) {
        when (type) {
            "moov" -> return true
            "mdat" -> return false
        }
    }
    return false
}

/** The top-level box types at the front of a file, in order. */
internal fun readTopLevelBoxTypes(file: File, max: Int = 16): List<String> = try {
    RandomAccessFile(file, "r").use { input ->
        val length = input.length()
        val types = ArrayList<String>(max)
        var offset = 0L
        while (types.size < max && offset + 8 <= length) {
            input.seek(offset)
            val size = input.readInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
            types += type
            if (size < 8L) break
            offset += size
        }
        types
    }
} catch (_: Exception) {
    emptyList()
}

/**
 * The same for a document that is only reachable through a content provider: the boxes are
 * walked by skipping, so nothing but the headers is read.
 */
internal fun readTopLevelBoxTypes(input: InputStream, max: Int = 16): List<String> = try {
    val types = ArrayList<String>(max)
    val header = ByteArray(8)
    while (types.size < max) {
        var read = 0
        while (read < 8) {
            val n = input.read(header, read, 8 - read)
            if (n < 0) return types
            read += n
        }
        val size = ((header[0].toLong() and 0xFF) shl 24) or ((header[1].toLong() and 0xFF) shl 16) or
            ((header[2].toLong() and 0xFF) shl 8) or (header[3].toLong() and 0xFF)
        types += String(header, 4, 4, Charsets.US_ASCII)
        if (size < 8L) break
        var remaining = size - 8L
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0L) return types
            remaining -= skipped
        }
    }
    types
} catch (_: Exception) {
    emptyList()
}
