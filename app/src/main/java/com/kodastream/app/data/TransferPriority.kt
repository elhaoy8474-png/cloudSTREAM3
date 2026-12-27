package com.kodastream.app.data

import java.util.concurrent.atomic.AtomicInteger

/**
 * Which transfer the user is waiting for.
 *
 * A video download he started outranks the manga chapter queue, which runs in the
 * background and can always wait for its turn. Without this the chapter queue keeps
 * pulling pages over the same link while the episode he tapped sits at zero, and the
 * two split the bandwidth so neither finishes.
 *
 * The count is deliberately a counter, not a boolean: two episodes downloading at once
 * both have to finish before the chapter queue is allowed back in.
 */
object TransferPriority {
    private val userDownloads = AtomicInteger(0)

    /** True while at least one video download the user started is running. */
    val userWaiting: Boolean get() = userDownloads.get() > 0

    fun userDownloadStarted() {
        userDownloads.incrementAndGet()
    }

    fun userDownloadFinished() {
        userDownloads.updateAndGet { current -> if (current > 0) current - 1 else 0 }
    }
}
