package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of multi-connection direct downloads, without a device: when a file
 * may be split, how big the pieces are, and where a killed download continues.
 */
class DownloadDirectPiecesTest {

    private val mb = 1024L * 1024L

    @Test
    fun directConcurrencyIsClampedToTheSupportedRange() {
        assertEquals(1, directConcurrency(0))
        assertEquals(1, directConcurrency(-2))
        assertEquals(4, directConcurrency(4))
        assertEquals(8, directConcurrency(8))
        assertEquals(8, directConcurrency(50))
    }

    @Test
    fun smallFilesAreNotSplit() {
        assertFalse(shouldSegmentDirect(acceptRanges = true, total = MIN_SEGMENTED_BYTES - 1, connections = 4))
        assertTrue(shouldSegmentDirect(acceptRanges = true, total = MIN_SEGMENTED_BYTES, connections = 4))
        assertTrue(shouldSegmentDirect(acceptRanges = true, total = 200 * mb, connections = 8))
    }

    @Test
    fun filesWithoutRangeSupportAreNotSplit() {
        assertFalse(shouldSegmentDirect(acceptRanges = false, total = 200 * mb, connections = 4))
        assertFalse(shouldSegmentDirect(acceptRanges = true, total = 200 * mb, connections = 1))
        assertFalse(shouldSegmentDirect(acceptRanges = true, total = 0, connections = 4))
    }

    @Test
    fun pieceSizeSplitsTheFileIntoTworounds() {
        // Eight pieces for four connections, so the pool keeps working while the
        // append catches up.
        assertEquals(100 * mb / 8, directPieceSize(100 * mb, connections = 4))
        assertEquals(100 * mb / 16, directPieceSize(100 * mb, connections = 8))
        // Never smaller than the floor, even for a small file.
        assertEquals(MIN_DIRECT_PIECE_BYTES, directPieceSize(10 * mb, connections = 4))
        assertEquals(0L, directPieceSize(0, connections = 4))
    }

    @Test
    fun pieceRangesCoverTheFileExactlyOnce() {
        val total = 100 * mb
        val size = directPieceSize(total, connections = 4)
        var covered = 0L
        var index = 0
        while (true) {
            val range = pieceRange(total, size, index) ?: break
            assertEquals(covered, range.start)
            covered += range.length
            index++
        }
        assertEquals(total, covered)
        assertEquals(8, index)
        assertNull(pieceRange(total, size, 8))
        assertNull(pieceRange(total, size, -1))
        assertNull(pieceRange(0, size, 0))
        assertNull(pieceRange(total, 0, 0))
    }

    @Test
    fun lastPieceIsShort() {
        val total = 10 * mb
        val size = directPieceSize(total, connections = 4)
        val last = pieceRange(total, size, 2)
        assertEquals(total - 1, last?.end)
        assertEquals(total - 2 * size, last?.length)
        assertNull(pieceRange(total, size, 3))
    }

    @Test
    fun aFreshDownloadStartsAtZero() {
        val plan = planDirectResume(
            recordedPieces = 0,
            recordedOffset = 0L,
            recordedTotal = 0L,
            recordedPieceSize = 0L,
            actualLength = 0L,
            total = 100 * mb,
        )
        assertEquals(0, plan?.startPiece)
        assertEquals(0L, plan?.truncateTo)
    }

    @Test
    fun aKilledDownloadContinuesFromTheLastCommittedPiece() {
        // Three pieces were appended (60MB of a 200MB file), the fourth was in
        // flight when the process died: the file holds 75MB of it.
        val plan = planDirectResume(
            recordedPieces = 3,
            recordedOffset = 60 * mb,
            recordedTotal = 200 * mb,
            recordedPieceSize = 20 * mb,
            actualLength = 75 * mb,
            total = 200 * mb,
        )
        assertEquals(3, plan?.startPiece)
        assertEquals(60 * mb, plan?.truncateTo)
    }

    @Test
    fun aChangedTotalFallsBackToOneConnection() {
        val plan = planDirectResume(
            recordedPieces = 3,
            recordedOffset = 60 * mb,
            recordedTotal = 200 * mb,
            recordedPieceSize = 20 * mb,
            actualLength = 60 * mb,
            total = 210 * mb,
        )
        assertNull(plan)
    }

    @Test
    fun aFileShorterThanTheRecordedOffsetFallsBackToOneConnection() {
        val plan = planDirectResume(
            recordedPieces = 3,
            recordedOffset = 60 * mb,
            recordedTotal = 200 * mb,
            recordedPieceSize = 20 * mb,
            actualLength = 12 * mb,
            total = 200 * mb,
        )
        assertNull(plan)
    }

    @Test
    fun aRecordWithoutPieceSizeFallsBackToOneConnection() {
        val plan = planDirectResume(
            recordedPieces = 3,
            recordedOffset = 60 * mb,
            recordedTotal = 200 * mb,
            recordedPieceSize = 0L,
            actualLength = 60 * mb,
            total = 200 * mb,
        )
        assertNull(plan)
    }
}
