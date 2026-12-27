package com.kodastream.app.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedCollapseDetectorTest {
    @Test
    fun aSteadyFastConnectionIsLeftAlone() {
        val detector = SpeedCollapseDetector()
        var bytes = 0L
        var now = 1_000_000L
        assertFalse(detector.sample(now, bytes))
        repeat(20) {
            now += 5_000
            bytes += 1_000_000 // 200 KB/s every window
            assertFalse(detector.sample(now, bytes))
        }
    }

    @Test
    fun aCollapseToAFifthOfTheRecentRateTearsTheConnectionDown() {
        val detector = SpeedCollapseDetector()
        var now = 1_000_000L
        var bytes = 0L
        detector.sample(now, bytes)
        // Three healthy windows first, so there is a baseline to compare against.
        repeat(3) {
            now += 5_000
            bytes += 1_000_000
            assertFalse(detector.sample(now, bytes))
        }
        // Then it crawls: 100 KB in five seconds where it used to do a megabyte.
        now += 5_000
        bytes += 100_000
        assertTrue(detector.sample(now, bytes))
    }

    @Test
    fun aConnectionUnderTheFloorIsTornDownEvenWithNoBaseline() {
        val detector = SpeedCollapseDetector()
        var now = 1_000_000L
        var bytes = 0L
        detector.sample(now, bytes)
        // 10 KB per five seconds is 2 KB/s: under the 50 KB/s floor.
        now += 5_000
        bytes += 10_000
        assertFalse(detector.sample(now, bytes)) // still inside the warmup window
        now += 5_000
        bytes += 10_000
        assertTrue(detector.sample(now, bytes))
    }

    @Test
    fun theFirstWindowsAreNotJudged() {
        val detector = SpeedCollapseDetector()
        assertFalse(detector.sample(0L, 0L))
        // A connection that has only just opened is not slow yet.
        assertFalse(detector.sample(5_000L, 1_000L))
        assertFalse(detector.hasBaseline)
    }
}
