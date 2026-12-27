package com.kodastream.app.downloads

/**
 * Watches one connection's speed and says when it has collapsed.
 *
 * A transfer can keep the socket open and still stop moving: the host throttles it, the
 * mobile network hands over to a cell that is not really there, or a middlebox stalls it.
 * The watchdog only sees that nothing reached the file, so it waits minutes before acting.
 * This samples the rate while bytes are flowing, the way a download manager does: if the
 * rate falls under a fifth of the recent one, or under 50 KB/s outright, the connection is
 * dead weight and the same range is better off on a new one.
 *
 * The decision is pure so the thresholds are testable without a network.
 */
internal class SpeedCollapseDetector(
    private val sampleEveryMs: Long = 5_000L,
    private val collapseRatio: Double = 0.2,
    private val floorBytesPerSecond: Double = 50_000.0,
    private val warmupMs: Long = 10_000L,
) {
    private var initialized = false
    private var startedAt = 0L
    private var lastSampleAt = 0L
    private var lastSampleBytes = 0L
    private var recentRate = 0.0

    /** True once this connection has been measured long enough to judge it. */
    var hasBaseline: Boolean = false
        private set

    /**
     * Feeds the bytes written so far on this connection. Returns true when the rate has
     * collapsed and the caller should drop the connection and re-open the same range.
     */
    fun sample(now: Long, bytes: Long): Boolean {
        if (!initialized) {
            initialized = true
            startedAt = now
            lastSampleAt = now
            lastSampleBytes = bytes
            return false
        }
        val elapsed = now - lastSampleAt
        if (elapsed < sampleEveryMs) return false
        val delta = bytes - lastSampleBytes
        lastSampleAt = now
        lastSampleBytes = bytes
        val rate = delta * 1_000.0 / elapsed.coerceAtLeast(1L)
        if (now - startedAt < warmupMs) {
            // Too early to judge a connection that has only just opened.
            recentRate = if (recentRate <= 0.0) rate else recentRate * 0.6 + rate * 0.4
            return false
        }
        val collapsed = (recentRate > 0.0 && rate < recentRate * collapseRatio) ||
            rate < floorBytesPerSecond
        if (collapsed) return true
        recentRate = if (recentRate <= 0.0) rate else recentRate * 0.6 + rate * 0.4
        hasBaseline = true
        return false
    }
}

/** Thrown when a connection's speed collapses and the range should be re-opened. */
internal class SpeedCollapseException(val bytesPerSecond: Double) :
    java.io.IOException("Transfer speed collapsed to ${bytesPerSecond.toLong()} B/s")

/** How many times one task may re-open a connection that collapsed before giving up. */
internal const val MAX_SPEED_RESTARTS = 5
