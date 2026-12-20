package com.kodastream.app.downloads

import com.kodastream.app.data.DownloadStore
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The size a download shows before it is finished, without a device: what the
 * HLS playlist says the stream will weigh, and which number the bar fills
 * against.
 */
class DownloadExpectedSizeTest {

    private val mediaPlaylist = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:10
        #EXT-X-MEDIA-SEQUENCE:0
        #EXTINF:10.0,
        seg0.ts
        #EXTINF:10.0,
        seg1.ts
        #EXTINF:6.5,
        seg2.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Test
    fun durationIsTheSumOfTheSegments() {
        assertEquals(26.5, playlistDurationSeconds(mediaPlaylist), 0.001)
        assertEquals(0.0, playlistDurationSeconds("#EXTM3U"), 0.001)
    }

    @Test
    fun thePlaylistsOwnBitrateWins() {
        val withBitrate = mediaPlaylist.replace(
            "#EXT-X-MEDIA-SEQUENCE:0",
            "#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-BITRATE:1400",
        )
        assertEquals(1_400_000L, playlistBitsPerSecond(withBitrate, fallbackBits = 900_000L))
        // No #EXT-X-BITRATE: the variant's advertised bandwidth stands in.
        assertEquals(900_000L, playlistBitsPerSecond(mediaPlaylist, fallbackBits = 900_000L))
        assertEquals(0L, playlistBitsPerSecond(mediaPlaylist, fallbackBits = 0L))
    }

    @Test
    fun sizeIsDurationTimesBitrate() {
        assertEquals(4_637_500L, expectedHlsBytes(durationSeconds = 26.5, bitsPerSecond = 1_400_000L))
        // Nothing to work from: no number rather than a made-up one.
        assertEquals(0L, expectedHlsBytes(durationSeconds = 0.0, bitsPerSecond = 1_400_000L))
        assertEquals(0L, expectedHlsBytes(durationSeconds = 26.5, bitsPerSecond = 0L))
    }

    @Test
    fun bandwidthIsReadFromTheChosenVariant() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=640x360
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1920x1080
            hi/index.m3u8
        """.trimIndent()
        assertEquals(
            2_400_000L,
            variantBandwidth(master, "https://cdn.example.com/master.m3u8", "https://cdn.example.com/hi/index.m3u8"),
        )
        assertEquals(
            400_000L,
            variantBandwidth(master, "https://cdn.example.com/master.m3u8", "https://cdn.example.com/low/index.m3u8"),
        )
        assertEquals(
            0L,
            variantBandwidth(master, "https://cdn.example.com/master.m3u8", "https://cdn.example.com/none/index.m3u8"),
        )
    }

    @Test
    fun theBarFillsAgainstBytesOnceATotalIsKnown() {
        val download = DownloadStore.Download(
            id = "provider|https://example.com/title|1|2",
            apiName = "provider",
            url = "https://example.com/title",
            title = "Title",
            fileName = "Title S01E02.ts",
            linkUrl = "https://example.com/title/index.m3u8",
            streamType = "hls",
            receivedBytes = 250L,
            totalBytes = 1000L,
            totalBytesApproximate = true,
            hlsSegment = 1,
            hlsTotal = 10,
        )
        // Half the bytes, not a tenth of the segments.
        assertEquals(0.25f, download.progressFraction, 0.0001f)
        // With no total yet, the segment count is the honest fallback.
        assertEquals(0.1f, download.copy(totalBytes = 0L).progressFraction, 0.0001f)
    }
}
