package com.kodastream.app.data

import java.util.concurrent.atomic.AtomicReference

/**
 * Where the player is reading a file that is still downloading.
 *
 * The player publishes this and the download queue reads it: while he is watching an
 * episode that is still arriving, the other downloads stay queued instead of splitting
 * the link with him, so the file he is watching gets the bandwidth and stops buffering.
 *
 * It carries a position rather than a byte range on purpose. Ranges inside a single file
 * would need to be written out of order, and the target is a SAF document that only opens
 * as a stream - so the downloader cannot fill a hole ahead of the cursor. What it can do,
 * and does, is make sure the file he is watching is the only one competing for the link.
 */
object PlayheadPosition {
    data class Playhead(
        val downloadId: String,
        val positionMs: Long,
        val durationMs: Long,
        val updatedAt: Long,
    ) {
        /** How far through the file he is, 0..1, or 0 when the duration is unknown. */
        val fraction: Float
            get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }

    private val current = AtomicReference<Playhead?>(null)

    /** The download being watched, or null when nothing local is playing. */
    fun watched(): Playhead? = current.get()

    fun publish(downloadId: String?, positionMs: Long, durationMs: Long, now: Long = System.currentTimeMillis()) {
        if (downloadId.isNullOrBlank()) {
            current.set(null)
            return
        }
        current.set(Playhead(downloadId, positionMs, durationMs, now))
    }

    /** Called when playback stops, so the queue is not held back by a stale entry. */
    fun clear(downloadId: String? = null) {
        val existing = current.get() ?: return
        if (downloadId == null || existing.downloadId == downloadId) current.set(null)
    }

    /** The download id holding the queue back right now, if it was updated recently. */
    fun active(now: Long = System.currentTimeMillis(), freshWithinMs: Long = 60_000L): String? {
        val existing = current.get() ?: return null
        return existing.downloadId.takeIf { now - existing.updatedAt <= freshWithinMs }
    }
}
