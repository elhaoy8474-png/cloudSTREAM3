package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class HlsByteRangeTest {
    @Test
    fun parsesExplicitAndImplicitOffsetsForTheSameResource() {
        val playlist = """
            #EXTM3U
            #EXT-X-BYTERANGE:100@0
            shared.ts
            #EXT-X-BYTERANGE:80
            shared.ts
            #EXT-X-BYTERANGE:50@400
            shared.ts
        """.trimIndent()

        val parsed = parseHlsByteRangePlaylist(playlist, "https://cdn.example/stream/list.m3u8")
        assertEquals(
            listOf(
                HlsMediaSegment("https://cdn.example/stream/shared.ts", HlsByteRange(100, 0)),
                HlsMediaSegment("https://cdn.example/stream/shared.ts", HlsByteRange(80, 100)),
                HlsMediaSegment("https://cdn.example/stream/shared.ts", HlsByteRange(50, 400)),
            ),
            parsed.segments,
        )
    }

    @Test
    fun implicitOffsetRequiresTheImmediatelyPreviousMediaSegmentToShareTheResource() {
        val playlist = """
            #EXTM3U
            #EXT-X-BYTERANGE:10@20
            a.ts
            #EXT-X-BYTERANGE:5@0
            b.ts
            #EXT-X-BYTERANGE:4
            a.ts
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) {
            parseHlsByteRangePlaylist(playlist, "https://cdn.example/path/index.m3u8")
        }
    }

    @Test
    fun aFullResourceSegmentResetsTheImplicitRangeOffset() {
        val playlist = """
            #EXTM3U
            #EXT-X-BYTERANGE:10@0
            shared.ts
            full.ts
            #EXT-X-BYTERANGE:5
            shared.ts
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) {
            parseHlsByteRangePlaylist(playlist, "https://cdn.example/list.m3u8")
        }
    }

    @Test
    fun rejectsImplicitOffsetWithoutPriorRangeForThatResource() {
        val playlist = """
            #EXTM3U
            #EXT-X-BYTERANGE:10
            shared.ts
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) {
            parseHlsByteRangePlaylist(playlist, "https://cdn.example/list.m3u8")
        }
    }

    @Test
    fun rejectsMalformedZeroAndOverflowingRanges() {
        assertNull(parseHlsByteRange("0@0"))
        assertNull(parseHlsByteRange("-1@0"))
        assertNull(parseHlsByteRange("10@-1"))
        assertNull(parseHlsByteRange("10@9223372036854775807"))
        assertNull(parseHlsByteRange("not-a-range"))
    }

    @Test
    fun parsesMapByteRangeAlongsideItsUri() {
        val playlist = """
            #EXTM3U
            #EXT-X-MAP:URI="shared.mp4",BYTERANGE="720@0"
            #EXT-X-BYTERANGE:500@720
            shared.mp4
        """.trimIndent()

        val parsed = parseHlsByteRangePlaylist(playlist, "https://cdn.example/media/list.m3u8")
        assertEquals(HlsMediaMap("https://cdn.example/media/shared.mp4", HlsByteRange(720, 0)), parsed.initMap)
        assertEquals(HlsByteRange(500, 720), parsed.segments.single().byteRange)
    }

    @Test
    fun hlsAesIvUsesExplicitHexOrMediaSequenceBigEndian() {
        assertEquals(
            listOf(0x00, 0x00, 0x00, 0x2A),
            hlsSegmentIv("0x2A", 42L).takeLast(4).map { it.toInt() and 0xFF },
        )
        assertEquals(
            listOf(0x00, 0x00, 0x00, 0x2A),
            hlsSegmentIv("", 42L).takeLast(4).map { it.toInt() and 0xFF },
        )
    }

    @Test
    fun mapRangeDoesNotImplicitlySetTheFirstMediaSegmentOffset() {
        val playlist = """
            #EXTM3U
            #EXT-X-MAP:URI="shared.mp4",BYTERANGE="720@0"
            #EXT-X-BYTERANGE:500
            shared.mp4
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) {
            parseHlsByteRangePlaylist(playlist, "https://cdn.example/media/list.m3u8")
        }
    }

    @Test
    fun supportsMapByteRangeWithAttributesInEitherOrder() {
        val first = parseHlsByteRangePlaylist(
            """#EXT-X-MAP:BYTERANGE="64@128",URI="init.mp4"""",
            "https://cdn.example/list.m3u8",
        )
        val second = parseHlsByteRangePlaylist(
            """#EXT-X-MAP:URI="init.mp4",BYTERANGE="64@128"""",
            "https://cdn.example/list.m3u8",
        )
        assertEquals(HlsByteRange(64, 128), first.initMap?.byteRange)
        assertEquals(HlsByteRange(64, 128), second.initMap?.byteRange)
    }
}
