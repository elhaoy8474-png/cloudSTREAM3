package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class StagedMoveTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun part(bytes: Int): File =
        folder.newFile("x.part").also { it.writeBytes(ByteArray(bytes) { 7 }) }

    @Test
    fun aWholeCopyIsPublishedAndTheStagedFileGoes() {
        val source = part(5_000)
        val sink = ByteArrayOutputStream()
        val outcome = StagedMove.publish(source, 5_000, { sink }, { sink.size().toLong() })
        assertTrue(outcome is StagedMove.Outcome.Published)
        assertEquals(5_000, (outcome as StagedMove.Outcome.Published).bytes)
        assertEquals(5_000, sink.size())
        assertFalse(source.exists())
    }

    @Test
    fun aFailedCopyKeepsTheStagedFile() {
        val source = part(2_000)
        val outcome = StagedMove.publish(source, 2_000, { throw IOException("no space left") }, { 0L })
        assertTrue(outcome is StagedMove.Outcome.Failed)
        assertTrue(source.exists())
        assertEquals(2_000, source.length())
    }

    @Test
    fun aShortCopyIsAFailureAndNothingIsDeleted() {
        val source = part(2_000)
        // A sink that takes the first chunk and then stops: the copy is not whole.
        val sink = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (count == 0) super.write(b, off, len / 2)
            }
        }
        val outcome = StagedMove.publish(source, 2_000, { sink }, { sink.size().toLong() })
        assertTrue(outcome is StagedMove.Outcome.Failed)
        assertTrue(source.exists())
    }

    @Test
    fun aStagedFileShorterThanTheRecordIsRefusedBeforeCopying() {
        val source = part(1_000)
        var opened = false
        val outcome = StagedMove.publish(source, 4_000, { opened = true; ByteArrayOutputStream() }, { 4_000L })
        assertTrue(outcome is StagedMove.Outcome.Failed)
        assertFalse(opened)
        assertTrue(source.exists())
    }

    @Test
    fun aMissingStagedFileIsAFailure() {
        val outcome = StagedMove.publish(File(folder.root, "gone.part"), 0, { ByteArrayOutputStream() }, { 0L })
        assertTrue(outcome is StagedMove.Outcome.Failed)
    }

    @Test
    fun stagingIsRefusedWhenTheCushionWouldBeEaten() {
        val gb = 1024L * 1024L * 1024L
        // 3 GB free, a 1 GB file: allowed, the cushion still fits.
        assertTrue(StageBudget.canStage(3 * gb, gb))
        assertNull(StageBudget.refusal(3 * gb, gb))
        // 1.2 GB free for the same file: refused, because the copy would run the phone dry.
        assertFalse(StageBudget.canStage(1_200L * 1024L * 1024L, gb))
        assertNotNull(StageBudget.refusal(1_200L * 1024L * 1024L, gb))
        // Nothing left to fetch still needs a phone that works.
        assertFalse(StageBudget.canStage(100L * 1024L * 1024L, 0L))
    }
}
