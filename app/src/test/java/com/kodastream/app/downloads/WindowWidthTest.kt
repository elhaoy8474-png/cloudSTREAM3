package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class WindowWidthTest {
    @Test
    fun itStartsAtTheShareItWasGiven() {
        assertEquals(2, WindowWidth(max = 2).width)
        assertEquals(4, WindowWidth(max = 4).width)
    }

    @Test
    fun aGoodWindowDoesNotShrinkIt() {
        val width = WindowWidth(max = 3)
        width.observe(1_000_000.0)
        assertEquals(3, width.observe(1_000_000.0))
    }

    @Test
    fun aCollapsedWindowGivesASocketBackButNeverTheLastOne() {
        val width = WindowWidth(max = 3)
        width.observe(1_000_000.0)
        assertEquals(2, width.observe(200_000.0))
        assertEquals(1, width.observe(50_000.0))
        assertEquals(1, width.observe(10_000.0))
    }

    @Test
    fun itNeverGrowsPastItsShare() {
        val width = WindowWidth(max = 2)
        width.observe(1_000.0)
        repeat(10) { width.observe(5_000_000.0) }
        assertEquals(2, width.width)
    }

    @Test
    fun aZeroSampleIsIgnored() {
        val width = WindowWidth(max = 3)
        assertEquals(3, width.observe(0.0))
    }
}
