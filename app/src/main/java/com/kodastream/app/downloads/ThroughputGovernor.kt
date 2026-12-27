package com.kodastream.app.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * Segment concurrency that follows the measured throughput instead of sitting at a fixed
 * number.
 *
 * A fixed pool is wrong in both directions on a phone: on a good link three connections
 * leave most of the bandwidth unused, and on a congested one they make each other slower
 * and the segment timeouts start firing. This raises the number of segments in flight
 * while the rate holds or improves, and drops it as soon as the rate falls well below the
 * running average. The caller's configured value stays the ceiling, and [min] the floor,
 * so nothing here can exceed what the settings and the per-host cap already allow.
 */
internal class ThroughputGovernor(
    private val min: Int = 1,
    private val max: Int,
    private val upSamples: Int = 3,
    private val upRatio: Double = 0.9,
    private val downRatio: Double = 0.6,
) {
    private val inFlight = MutableStateFlow(0)

    @Volatile
    var target: Int = min.coerceAtLeast(1).coerceAtMost(max)
        private set

    private var average = 0.0
    private var goodSamples = 0

    /** Waits until fewer than [target] segments are in flight, then counts this one. */
    suspend fun acquire() {
        while (true) {
            val current = inFlight.value
            if (current < target && inFlight.compareAndSet(current, current + 1)) return
            // The next completion re-checks the target, so this cannot wait forever.
            inFlight.first { it < target }
        }
    }

    fun release() {
        inFlight.update { current -> if (current > 0) current - 1 else 0 }
    }

    /**
     * Feeds one completed transfer's rate and returns the new target. A rate well under
     * the running average costs one slot immediately; a rate at or above it earns a slot
     * every [upSamples] completions, so one lucky segment cannot open the floodgates.
     */
    fun observe(bytesPerSecond: Double): Int {
        if (bytesPerSecond <= 0.0) return target
        if (average <= 0.0) {
            average = bytesPerSecond
            return target
        }
        val ratio = bytesPerSecond / average
        average = average * 0.7 + bytesPerSecond * 0.3
        when {
            ratio < downRatio -> {
                target = (target - 1).coerceAtLeast(min.coerceAtLeast(1))
                goodSamples = 0
            }
            ratio >= upRatio -> {
                goodSamples++
                if (goodSamples >= upSamples) {
                    target = (target + 1).coerceAtMost(max)
                    goodSamples = 0
                }
            }
            else -> goodSamples = 0
        }
        return target
    }
}
