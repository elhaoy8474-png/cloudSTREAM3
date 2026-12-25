package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The watchdog is the only thing that notices a download which is not moving. Before it,
 * every recovery rule needed an exception, so a call that opened and said nothing left the
 * item at zero bytes for ever.
 */
class WatchdogTest {

    private val now = 10_000_000L

    @Test
    fun aDownloadThatJustStartedIsLeftAlone() {
        assertEquals(
            WatchdogVerdict.OK,
            watchdogVerdict(0L, 0, now - 5_000L, now, hasLiveJob = true),
        )
    }

    @Test
    fun aDownloadWithNoFirstBytePastTheDeadlineIsStuck() {
        assertEquals(
            WatchdogVerdict.STUCK,
            watchdogVerdict(0L, 0, now - 91_000L, now, hasLiveJob = true),
        )
    }

    @Test
    fun aDownloadThatHasBytesGetsTheLongerDeadline() {
        // 91 s of quiet is a stall at zero bytes but still fine once data has arrived.
        assertEquals(
            WatchdogVerdict.OK,
            watchdogVerdict(5_000_000L, 0, now - 91_000L, now, hasLiveJob = true),
        )
        assertEquals(
            WatchdogVerdict.STUCK,
            watchdogVerdict(5_000_000L, 0, now - 301_000L, now, hasLiveJob = true),
        )
    }

    @Test
    fun anHlsDownloadWithSegmentsAlreadyWrittenIsNotAFirstByteStall() {
        // A resumed HLS download can have segments committed and zero bytes of its own.
        assertEquals(
            WatchdogVerdict.OK,
            watchdogVerdict(0L, 12, now - 91_000L, now, hasLiveJob = true),
        )
    }

    @Test
    fun aRunningRecordWithNoLiveJobGoesBackToTheQueue() {
        assertEquals(
            WatchdogVerdict.NO_JOB,
            watchdogVerdict(0L, 0, now - 91_000L, now, hasLiveJob = false),
        )
    }

    @Test
    fun anUnknownStartTimeIsMeasuredFromNow() {
        assertEquals(
            WatchdogVerdict.OK,
            watchdogVerdict(0L, 0, 0L, now, hasLiveJob = true),
        )
    }
}
