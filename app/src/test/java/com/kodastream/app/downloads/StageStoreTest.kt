package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StageStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun store() = StageStore(folder.newFolder("stage"))

    @Test
    fun aStateSurvivesARestart() {
        val dir = folder.newFolder("stage2")
        val store = StageStore(dir)
        store.write("ep1", StageState(bytes = 4_096, pieces = 2, pieceSize = 2_048, total = 10_000, updatedAt = 7))
        val reopened = StageStore(dir)
        val state = reopened.read("ep1")!!
        assertEquals(4_096, state.bytes)
        assertEquals(2, state.pieces)
        assertEquals(10_000, state.total)
    }

    @Test
    fun aMissingStateReadsAsNull() {
        assertNull(store().read("nothing"))
    }

    @Test
    fun aCorruptStateReadsAsNullInsteadOfCrashing() {
        val dir = folder.newFolder("stage3")
        val store = StageStore(dir)
        store.stateFile("ep1").writeText("this is not a state file")
        assertNull(store.read("ep1"))
    }

    @Test
    fun thePartFileIsCutBackToTheDurableByte() {
        val dir = folder.newFolder("stage4")
        val store = StageStore(dir)
        val part = store.partFile("ep1")
        part.writeBytes(ByteArray(10_000))
        store.alignToState("ep1", StageState(bytes = 4_096))
        assertEquals(4_096, part.length())
    }

    @Test
    fun clearingRemovesBothFiles() {
        val dir = folder.newFolder("stage5")
        val store = StageStore(dir)
        store.write("ep1", StageState(bytes = 1))
        store.partFile("ep1").writeBytes(ByteArray(1))
        store.clear("ep1")
        assertTrue(!store.partFile("ep1").exists() && !store.stateFile("ep1").exists())
    }

    @Test
    fun differentDownloadsNeverShareFiles() {
        val store = store()
        assertTrue(store.partFile("a|b|1|1") != store.partFile("a|b|1|2"))
    }

    @Test
    fun ensureDirMakesTheFolderAndReplacesAFileInItsPlace() {
        val path = File(folder.root, "stage3")
        val store = StageStore(path)
        assertTrue(store.ensureDir())
        assertTrue(path.isDirectory)
        // A file where the folder belongs is cleared, not left to fail every download.
        path.delete()
        path.writeText("not a folder")
        assertTrue(store.ensureDir())
        assertTrue(path.isDirectory)
    }

    @Test
    fun partFilesAreNamedSoTheyCannotBeMistakenForVideo() {
        val store = StageStore(folder.newFolder("stage4"))
        val name = store.partFile("episode-1").name
        assertTrue(name.startsWith("dlpart-"))
        assertTrue(name.endsWith(".part"))
    }
}
