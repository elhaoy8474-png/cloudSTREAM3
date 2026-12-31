package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StagePlannerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val gb = 1024L * 1024L * 1024L

    @Test
    fun aFileWithRoomIsStagedAndResumesFromThePartFile() {
        val plan = StagePlanner.plan(
            free = 8 * gb,
            remaining = 2 * gb,
            stagedLength = 1_000,
            recordedBytes = 1_000,
            directLength = 0,
        )
        assertTrue(plan.staged)
        assertEquals(1_000, plan.startOffset)
        assertEquals(0, plan.truncateTo)
        assertNull(plan.refusal)
    }

    @Test
    fun aPartFileLongerThanTheSavedByteIsCutBack() {
        val plan = StagePlanner.plan(8 * gb, 2 * gb, stagedLength = 5_000, recordedBytes = 4_000, directLength = 0)
        assertTrue(plan.staged)
        assertEquals(4_000, plan.startOffset)
        assertEquals(4_000, plan.truncateTo)
    }

    @Test
    fun aSavedBytePastTheEndOfThePartFileIsIgnored() {
        // The state says 9 000 but the file only holds 3 000: those bytes are not there.
        val plan = StagePlanner.plan(8 * gb, 2 * gb, stagedLength = 3_000, recordedBytes = 9_000, directLength = 0)
        assertTrue(plan.staged)
        assertEquals(3_000, plan.startOffset)
        assertEquals(0, plan.truncateTo)
    }

    @Test
    fun anEmptyPartFileStartsAtZero() {
        val plan = StagePlanner.plan(8 * gb, 2 * gb, stagedLength = 0, recordedBytes = 7_000, directLength = 0)
        assertTrue(plan.staged)
        assertEquals(0, plan.startOffset)
    }

    @Test
    fun aPhoneWithoutRoomWritesStraightToTheFolderAndSaysWhy() {
        val plan = StagePlanner.plan(
            free = 600L * 1024L * 1024L,
            remaining = 900L * 1024L * 1024L,
            stagedLength = 0,
            recordedBytes = 400,
            directLength = 400,
        )
        assertFalse(plan.staged)
        assertNotNull(plan.refusal)
        assertEquals(400, plan.startOffset)
        assertEquals(0, plan.truncateTo)
    }

    @Test
    fun aDirectFileLongerThanTheSavedByteIsCutBackToo() {
        val plan = StagePlanner.plan(
            free = 100L * 1024L * 1024L,
            remaining = 0L,
            stagedLength = 0,
            recordedBytes = 400,
            directLength = 900,
        )
        assertFalse(plan.staged)
        assertEquals(400, plan.startOffset)
        assertEquals(400, plan.truncateTo)
    }

    @Test
    fun aPlanHandsBackTheTargetItNames() {
        val file = folder.newFile("p.part")
        val staged = StagePlanner.target(
            StagePlanner.plan(8 * gb, 1 * gb, 0, 0, 0),
            file,
        ) { error("must not fall back to the folder when there is room") }
        assertTrue(staged is StagedTarget)
    }

    @Test
    fun aStagedOnlyTransferResumesFromThePartFile() {
        // What every path uses now: no partial file in his folder, so the part file is
        // the only truth.
        val fresh = StagePlanner.staged(stagedLength = 0, recordedBytes = 5_000)
        assertTrue(fresh.staged)
        assertEquals(0, fresh.startOffset)
        assertEquals(0, fresh.truncateTo)

        val exact = StagePlanner.staged(stagedLength = 4_000, recordedBytes = 4_000)
        assertEquals(4_000, exact.startOffset)
        assertEquals(0, exact.truncateTo)
    }

    @Test
    fun aStagedTailPastTheConfirmedByteIsCutBack() {
        val torn = StagePlanner.staged(stagedLength = 5_000, recordedBytes = 4_000)
        assertEquals(4_000, torn.startOffset)
        assertEquals(4_000, torn.truncateTo)
    }

    @Test
    fun aStagedSavedBytePastTheEndOfTheFileIsIgnored() {
        val short = StagePlanner.staged(stagedLength = 3_000, recordedBytes = 9_000)
        assertEquals(3_000, short.startOffset)
        assertEquals(0, short.truncateTo)
    }
}
