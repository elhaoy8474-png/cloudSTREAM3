package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TransferTargetTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aStagedTargetAppendsAndReportsItsLength() {
        val target = StagedTarget(folder.newFile("a.part"))
        target.open(append = false).use { it.write(ByteArray(100)) }
        assertEquals(100, target.length)
        target.open(append = true).use { it.write(ByteArray(50)) }
        assertEquals(150, target.length)
    }

    @Test
    fun aStagedTargetCanBeCutBackToTheDurableByte() {
        val target = StagedTarget(folder.newFile("b.part"))
        target.open(append = false).use { it.write(ByteArray(1_000)) }
        target.truncate(400)
        assertEquals(400, target.length)
    }

    @Test
    fun truncatingPastTheEndDoesNotGrowTheFile() {
        val target = StagedTarget(folder.newFile("c.part"))
        target.open(append = false).use { it.write(ByteArray(10)) }
        target.truncate(500)
        assertEquals(10, target.length)
    }

    @Test
    fun aMissingStagedFileReadsAsEmpty() {
        assertEquals(0, StagedTarget(java.io.File(folder.root, "nope.part")).length)
    }

    @Test
    fun deletingRemovesTheBytes() {
        val target = StagedTarget(folder.newFile("d.part"))
        target.open(append = false).use { it.write(ByteArray(10)) }
        target.delete()
        assertTrue(target.length == 0L)
    }
}
