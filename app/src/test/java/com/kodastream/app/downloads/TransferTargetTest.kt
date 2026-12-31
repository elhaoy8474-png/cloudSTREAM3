package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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

    @Test
    fun aStagedTargetMakesItsFolderBeforeItOpensTheFile() {
        // The folder does not exist yet: the first open is what a download does, and it
        // used to fail with ENOENT because the stream was opened before mkdirs ran.
        val nested = File(folder.root, "staging/sub/deeper")
        val target = StagedTarget(File(nested, "x.part"))
        target.open(append = false).use { it.write(ByteArray(64)) }
        assertEquals(64, target.length)
        assertTrue(nested.isDirectory)
    }

    @Test
    fun aStagedTargetMakesItsFolderForAnAppendToo() {
        val nested = File(folder.root, "staging2")
        val target = StagedTarget(File(nested, "y.part"))
        target.open(append = true).use { it.write(ByteArray(32)) }
        assertEquals(32, target.length)
    }

    @Test
    fun aFileWhereTheStagingFolderBelongsIsClearedOutOfTheWay() {
        // An earlier build could leave a plain file at the staging path. Every download
        // would then fail forever, so the open clears it and makes the folder.
        val inTheWay = folder.newFile("staging3")
        val target = StagedTarget(File(inTheWay, "z.part"))
        target.open(append = false).use { it.write(ByteArray(8)) }
        assertEquals(8, target.length)
        assertTrue(inTheWay.isDirectory)
    }
}
