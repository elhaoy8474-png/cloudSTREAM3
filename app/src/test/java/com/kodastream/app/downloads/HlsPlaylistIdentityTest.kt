package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsPlaylistIdentityTest {

    private val parts = listOf(
        "https://cdn.example/seg0.ts|||-1@0",
        "https://cdn.example/seg1.ts|||-1@0",
        "https://cdn.example/seg2.ts|||-1@0",
    )

    @Test
    fun theSamePlaylistKeepsTheSameFingerprint() {
        assertEquals(
            hlsPlaylistFingerprint(0L, null, parts),
            hlsPlaylistFingerprint(0L, null, parts.toList()),
        )
    }

    @Test
    fun aChangeInAMiddleSegmentIsVisible() {
        // The old key only looked at the first and last segment, so this was invisible.
        val changed = listOf(parts[0], "https://cdn.example/other1.ts|||-1@0", parts[2])
        assertNotEquals(hlsPlaylistFingerprint(0L, null, parts), hlsPlaylistFingerprint(0L, null, changed))
    }

    @Test
    fun aRotatedMediaSequenceChangesTheFingerprint() {
        assertNotEquals(hlsPlaylistFingerprint(0L, null, parts), hlsPlaylistFingerprint(120L, null, parts))
    }

    @Test
    fun aDifferentInitSegmentChangesTheFingerprint() {
        assertNotEquals(
            hlsPlaylistFingerprint(0L, null, parts),
            hlsPlaylistFingerprint(0L, "https://cdn.example/init.mp4", parts),
        )
    }

    @Test
    fun aDifferentKeyOrByteRangeChangesTheFingerprint() {
        val keyed = listOf("https://cdn.example/seg0.ts|https://cdn.example/key|00||-1@0") + parts.drop(1)
        assertNotEquals(hlsPlaylistFingerprint(0L, null, parts), hlsPlaylistFingerprint(0L, null, keyed))
        val ranged = listOf("https://cdn.example/seg0.ts|||1024@0") + parts.drop(1)
        assertNotEquals(hlsPlaylistFingerprint(0L, null, parts), hlsPlaylistFingerprint(0L, null, ranged))
    }

    @Test
    fun theFingerprintIsSha256Hex() {
        assertEquals(64, hlsPlaylistFingerprint(0L, null, parts).length)
    }

    @Test
    fun anEmptyPlaylistHasNoFingerprint() {
        assertTrue(hlsPlaylistFingerprint(0L, null, emptyList()).isEmpty())
    }
}
