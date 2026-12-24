package com.kodastream.app.data

import com.kodastream.app.data.DownloadLocations.TrashEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrashRetentionTest {
    private val day = 24L * 60L * 60L * 1000L
    private val now = 1_000L * day

    private fun entry(ageDays: Long, uri: String) = TrashEntry(
        name = uri,
        sizeBytes = 10L,
        deletedAt = now - ageDays * day,
        trashUri = uri,
    )

    @Test
    fun nothingInsideTheWindowIsPurged() {
        val entries = listOf(entry(0, "a"), entry(3, "b"), entry(6, "c"))
        assertTrue(expiredTrash(entries, now).isEmpty())
    }

    @Test
    fun onlyWhatIsOlderThanSevenDaysGoes() {
        val entries = listOf(entry(1, "a"), entry(8, "b"), entry(30, "c"))
        assertEquals(listOf("b", "c"), expiredTrash(entries, now).map { it.trashUri })
    }

    @Test
    fun anEntryWithNoTimestampIsNeverPurged() {
        val entries = listOf(TrashEntry(name = "x", trashUri = "x", deletedAt = 0L))
        assertTrue(expiredTrash(entries, now).isEmpty())
    }
}
