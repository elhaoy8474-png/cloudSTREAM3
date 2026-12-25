package com.kodastream.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TrashNameTest {

    @Test
    fun aFreeNameIsKeptAsItIs() {
        assertEquals("episode.mp4", uniqueFileName("episode.mp4", emptySet()))
        assertEquals("episode.mp4", uniqueFileName("episode.mp4", setOf("other.mp4")))
    }

    @Test
    fun aTakenNameGetsASuffixBeforeTheExtension() {
        assertEquals(
            "episode (2).mp4",
            uniqueFileName("episode.mp4", setOf("episode.mp4")),
        )
        assertEquals(
            "episode (3).mp4",
            uniqueFileName("episode.mp4", setOf("episode.mp4", "episode (2).mp4")),
        )
    }

    @Test
    fun aNameWithNoExtensionStillGetsASuffix() {
        assertEquals("episode (2)", uniqueFileName("episode", setOf("episode")))
    }

    @Test
    fun aDotFileIsNotTreatedAsAnExtension() {
        // ".nomedia" has no base name to keep: suffix it whole rather than building " (2).nomedia".
        assertEquals(".nomedia (2)", uniqueFileName(".nomedia", setOf(".nomedia")))
    }
}
