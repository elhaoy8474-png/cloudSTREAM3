package com.kodastream.app.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderHealthMonitorTest {
    @Test
    fun successfulCallsTrackLatencyAndRemainHealthy() {
        ProviderHealthMonitor.reset()
        ProviderHealthMonitor.recordSuccess("Alpha", 120L, nowMs = 1_000L)
        ProviderHealthMonitor.recordSuccess("Alpha", 80L, nowMs = 2_000L)

        val health = ProviderHealthMonitor.health("Alpha")
        assertEquals(ProviderHealthState.HEALTHY, health?.state)
        assertEquals(2L, health?.successes)
        assertEquals(0L, health?.failures)
        assertEquals(100L, health?.averageLatencyMs)
        assertEquals(80L, health?.lastLatencyMs)
    }

    @Test
    fun repeatedFailuresOpenTheProviderCircuitAndSuccessClosesIt() {
        ProviderHealthMonitor.reset()
        repeat(3) { ProviderHealthMonitor.recordFailure("Alpha", "timeout", nowMs = 1_000L + it) }
        assertEquals(ProviderHealthState.UNAVAILABLE, ProviderHealthMonitor.health("Alpha")?.state)

        ProviderHealthMonitor.recordSuccess("Alpha", 50L, nowMs = 2_000L)
        assertEquals(ProviderHealthState.HEALTHY, ProviderHealthMonitor.health("Alpha")?.state)
        assertEquals(0, ProviderHealthMonitor.health("Alpha")?.consecutiveFailures)
    }

    @Test
    fun mixedRecentOutcomesMarkProviderDegraded() {
        ProviderHealthMonitor.reset()
        repeat(3) { ProviderHealthMonitor.recordSuccess("Beta", 100L, nowMs = it.toLong()) }
        repeat(3) { ProviderHealthMonitor.recordFailure("Beta", "HTTP 503", nowMs = 10L + it) }

        assertEquals(ProviderHealthState.DEGRADED, ProviderHealthMonitor.health("Beta")?.state)
    }

    @Test
    fun unknownProviderHasNoSyntheticHealthRecord() {
        ProviderHealthMonitor.reset()
        assertNull(ProviderHealthMonitor.health("missing"))
    }
}
