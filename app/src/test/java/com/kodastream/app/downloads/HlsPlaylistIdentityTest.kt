package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The playlist is the resume identity: a segment number only means something inside the
 * playlist it was counted in, so a fingerprint covers every segment in order with its key
 * and byte range, plus the media sequence and the init map.
 */
class HlsPlaylistIdentityTest {

    private val segments = listOf(
        "https://cdn.example/seg0.ts",
        "https://cdn.example/seg1.ts",
        "https://cdn.example/seg2.ts",
    )
    private val keys = listOf("||", "||", "||")

    private fun key(
        urls: List<String> = segments,
        descriptors: List<String> = keys,
        sequence: Long = 0L,
        init: String? = null,
    ) = hlsPlaylistKey(sequence, urls, descriptors, init)

    @Test
    fun theSamePlaylistKeepsTheSameFingerprint() {
        assertEquals(key(), key(urls = segments.toList()))
    }

    @Test
    fun aChangeInAMiddleSegmentIsVisible() {
        val changed = listOf(segments[0], "https://cdn.example/other1.ts", segments[2])
        assertNotEquals(key(), key(urls = changed))
    }

    @Test
    fun aRotatedMediaSequenceChangesTheFingerprint() {
        assertNotEquals(key(), key(sequence = 120L))
    }

    @Test
    fun aDifferentInitSegmentChangesTheFingerprint() {
        assertNotEquals(key(), key(init = "https://cdn.example/init.mp4"))
    }

    @Test
    fun aDifferentKeyOrByteRangeChangesTheFingerprint() {
        val keyed = listOf("https://cdn.example/key|00|", "||", "||")
        assertNotEquals(key(), key(descriptors = keyed))
        val ranged = listOf("|bytes=0-1023", "||", "||")
        assertNotEquals(key(), key(descriptors = ranged))
    }

    @Test
    fun theFingerprintIsSha256Hex() {
        assertEquals(64, key().length)
    }

    @Test
    fun anEmptyPlaylistHasNoFingerprint() {
        assertTrue(hlsPlaylistKey(0L, emptyList()).isEmpty())
    }
}
