package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProtocolValidationTest {
    @Test
    fun parsesAWellFormedContentRange() {
        assertEquals(ContentRange(100L, 199L, 1_000L), parseContentRange("bytes 100-199/1000"))
    }

    @Test
    fun acceptsUnknownTotalForProtocolRangesThatDoNotNeedFileSize() {
        val parsed = parseContentRange("bytes 10-19/*")
        assertEquals(ContentRange(10L, 19L, null), parsed)
        assertTrue(isExpectedContentRange(parsed, 10L, 19L))
    }

    @Test
    fun rejectsMalformedOrUnsatisfiedContentRanges() {
        assertNull(parseContentRange(null))
        assertNull(parseContentRange("bytes */1000"))
        assertNull(parseContentRange("items 100-199/1000"))
        assertNull(parseContentRange("bytes 199-100/1000"))
        assertNull(parseContentRange("bytes 0-10/10"))
        // A complete length of "*" is legal on the wire, but it must never satisfy a
        // check that needs the real file size (range probe, DONE, segmentation).
        val unknownTotal = parseContentRange("bytes 0-10/*")
        assertNull(unknownTotal?.total)
        assertTrue(!isExpectedContentRange(unknownTotal, 0L, 10L, 1_000L))
    }

    @Test
    fun validatesTheExactRequestedRangeAndTotal() {
        val parsed = parseContentRange("bytes 100-199/1000")
        assertTrue(isExpectedContentRange(parsed, 100L, 199L, 1_000L))
        assertTrue(!isExpectedContentRange(parsed, 200L, 299L, 1_000L))
        assertTrue(!isExpectedContentRange(parsed, 100L, 198L, 1_000L))
        assertTrue(!isExpectedContentRange(parsed, 100L, 199L, 2_000L))
    }

    @Test
    fun playlistIdentityIncludesMiddleSegmentsEncryptionAndInitializationMap() {
        val segments = listOf("s0", "s1", "s2")
        val original = hlsPlaylistKey(10L, segments, listOf("AES-128:keyA:ivA"), "initA")
        assertNotEquals(original, hlsPlaylistKey(10L, listOf("s0", "changed", "s2"), listOf("AES-128:keyA:ivA"), "initA"))
        assertNotEquals(original, hlsPlaylistKey(10L, segments, listOf("AES-128:keyB:ivA"), "initA"))
        assertNotEquals(original, hlsPlaylistKey(10L, segments, listOf("AES-128:keyA:ivA"), "initB"))
    }

    @Test
    fun playlistIdentityIsDeterministicAndOrderSensitive() {
        val segments = listOf("s0", "s1", "s2")
        assertEquals(
            hlsPlaylistKey(10L, segments, listOf("NONE", "AES-128:keyA"), "init"),
            hlsPlaylistKey(10L, segments.toList(), listOf("NONE", "AES-128:keyA"), "init"),
        )
        assertNotEquals(
            hlsPlaylistKey(10L, segments, emptyList(), null),
            hlsPlaylistKey(10L, segments.reversed(), emptyList(), null),
        )
    }
}
