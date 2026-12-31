package com.kodastream.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TreeHoldsTest {

    @Test
    fun theTreeRootItselfIsInTheTree() {
        assertTrue(DownloadStore.treeHolds("primary:Download", "primary:Download"))
    }

    @Test
    fun aChildOfTheTreeIsInTheTree() {
        assertTrue(DownloadStore.treeHolds("primary:Download", "primary:Download/Boyhood"))
        assertTrue(DownloadStore.treeHolds("primary:Download", "primary:Download:Boyhood"))
    }

    @Test
    fun aFolderFromAnotherTreeIsNot() {
        assertFalse(DownloadStore.treeHolds("primary:Download", "primary:Movies/Boyhood"))
        assertFalse(DownloadStore.treeHolds("primary:Download", "1A2B-3C4D:Download/Boyhood"))
    }

    @Test
    fun aSiblingWithTheSamePrefixIsNot() {
        // "Download2" starts with the same letters but is a different folder.
        assertFalse(DownloadStore.treeHolds("primary:Download", "primary:Download2/Boyhood"))
    }
}
