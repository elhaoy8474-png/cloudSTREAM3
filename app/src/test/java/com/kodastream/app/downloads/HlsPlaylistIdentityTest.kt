package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsPlaylistIdentityTest {

    private val playlist = listOf(
        "https://cdn.example/seg0.ts",
        "https://cdn.example/seg1.ts",
        "https://cdn.example/seg2.ts",
    )

    @Test
    fun theSamePlaylistKeepsTheSameKey() {
        assertEquals(
            hlsPlaylistKey(0L, playlist),
            hlsPlaylistKey(0L, playlist.toList()),
        )
    }

    @Test
    fun aPlaylistWithOtherSegmentsGetsAnotherKey() {
        val other = listOf(
            "https://cdn.example/seg0.ts",
            "https://cdn.example/seg1.ts",
            "https://cdn.example/seg9.ts",
        )
        assertNotEquals(hlsPlaylistKey(0L, playlist), hlsPlaylistKey(0L, other))
    }

    @Test
    fun aRotatedMediaSequenceGetsAnotherKey() {
        assertNotEquals(hlsPlaylistKey(0L, playlist), hlsPlaylistKey(120L, playlist))
    }

    @Test
    fun aLongerPlaylistGetsAnotherKey() {
        assertNotEquals(hlsPlaylistKey(0L, playlist), hlsPlaylistKey(0L, playlist + "https://cdn.example/seg3.ts"))
    }

    @Test
    fun anEmptyPlaylistHasNoKey() {
        assertTrue(hlsPlaylistKey(0L, emptyList()).isEmpty())
    }
}
