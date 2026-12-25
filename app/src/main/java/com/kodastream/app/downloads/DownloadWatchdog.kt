package com.kodastream.app.downloads

/** What the watchdog decides about one download that is supposed to be running. */
internal enum class WatchdogVerdict { OK, NO_JOB, STUCK }

/**
 * A download that has written nothing for [firstByteDeadlineMs], or has stopped advancing
 * for [stallDeadlineMs], is stuck. If no live job is behind the record it only needs to go
 * back in the queue; if a job is there and silent, it has to be pulled out.
 */
internal fun watchdogVerdict(
    receivedBytes: Long,
    hlsSegment: Int,
    lastProgressAt: Long,
    now: Long,
    hasLiveJob: Boolean,
    firstByteDeadlineMs: Long = 90_000L,
    stallDeadlineMs: Long = 5L * 60L * 1_000L,
): WatchdogVerdict {
    val since = if (lastProgressAt > 0L) lastProgressAt else now
    val quietFor = now - since
    val nothingYet = receivedBytes <= 0L && hlsSegment <= 0
    val deadline = if (nothingYet) firstByteDeadlineMs else stallDeadlineMs
    if (quietFor < deadline) return WatchdogVerdict.OK
    return if (hasLiveJob) WatchdogVerdict.STUCK else WatchdogVerdict.NO_JOB
}
