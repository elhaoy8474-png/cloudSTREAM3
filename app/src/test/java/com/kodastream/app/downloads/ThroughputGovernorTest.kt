package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class ThroughputGovernorTest {
    @Test
    fun itStartsAtTheFloorAndNeverExceedsTheCeiling() {
        val governor = ThroughputGovernor(min = 1, max = 3)
        assertEquals(1, governor.target)
        // A steady stream of good samples climbs one step at a time and stops at max.
        var rate = 1_000_000.0
        repeat(40) {
            governor.observe(rate)
            rate *= 1.05
        }
        assertEquals(3, governor.target)
    }

    @Test
    fun aSustainedDropInRateCostsASlot() {
        val governor = ThroughputGovernor(min = 1, max = 6, upSamples = 1)
        governor.observe(1_000_000.0)
        // upSamples = 1 makes each good sample worth a slot.
        governor.observe(1_000_000.0)
        governor.observe(1_000_000.0)
        assertEquals(3, governor.target)
        // A quarter of the running average is a collapse, not noise.
        governor.observe(250_000.0)
        assertEquals(2, governor.target)
    }

    @Test
    fun itNeverFallsBelowTheFloorAndIgnoresEmptySamples() {
        val governor = ThroughputGovernor(min = 2, max = 4)
        assertEquals(2, governor.target)
        governor.observe(0.0)
        governor.observe(-5.0)
        assertEquals(2, governor.target)
        governor.observe(1_000_000.0)
        governor.observe(1.0)
        assertEquals(2, governor.target)
    }

    @Test
    fun oneFastSegmentDoesNotOpenTheFloodgates() {
        val governor = ThroughputGovernor(min = 1, max = 6, upSamples = 3)
        governor.observe(500_000.0)
        governor.observe(500_000.0)
        assertEquals(1, governor.target)
        governor.observe(900_000.0)
        assertEquals(1, governor.target)
        // Third good sample in a row: one more slot, not a jump to the ceiling.
        governor.observe(900_000.0)
        assertEquals(2, governor.target)
        governor.observe(900_000.0)
        assertEquals(2, governor.target)
    }
}
