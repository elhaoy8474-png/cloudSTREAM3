package com.kodastream.app.downloads

/**
 * How many pieces one file asks for in its next window.
 *
 * A fixed width is wrong in both directions: four sockets on a host that only serves one
 * connection well make every piece slower, and one socket on a host that would serve four
 * wastes the line. This follows the measured rate instead - it adds a socket after two
 * windows that held or improved, and gives one back as soon as a window collapses - and it
 * never asks for zero, because a file that is running must always have a connection.
 */
internal class WindowWidth(
    private val min: Int = 1,
    private val max: Int,
) {
    var width: Int = max.coerceIn(min.coerceAtLeast(1), max.coerceAtLeast(1))
        private set

    private var recent = 0.0
    private var goodWindows = 0

    /**
     * Feeds one finished window's rate and returns the width for the next one. The ceiling
     * is the share of the socket budget this file was given, so growing here can never
     * exceed what the scheduler allotted.
     */
    fun observe(bytesPerSecond: Double): Int {
        if (bytesPerSecond <= 0.0) return width
        if (recent <= 0.0) {
            recent = bytesPerSecond
            return width
        }
        val ratio = bytesPerSecond / recent
        recent = recent * 0.6 + bytesPerSecond * 0.4
        when {
            ratio < COLLAPSE_RATIO -> {
                width = (width - 1).coerceAtLeast(min.coerceAtLeast(1))
                goodWindows = 0
            }
            ratio >= HOLD_RATIO -> {
                goodWindows++
                if (goodWindows >= WINDOWS_TO_GROW) {
                    width = (width + 1).coerceAtMost(max.coerceAtLeast(min.coerceAtLeast(1)))
                    goodWindows = 0
                }
            }
            else -> goodWindows = 0
        }
        return width
    }

    private companion object {
        /** A window that kept at least this much of the running rate is not a regression. */
        const val HOLD_RATIO = 0.95

        /** A window that fell under this much of the running rate costs a socket. */
        const val COLLAPSE_RATIO = 0.6

        /** Consecutive good windows before another socket is worth trying. */
        const val WINDOWS_TO_GROW = 2
    }
}
