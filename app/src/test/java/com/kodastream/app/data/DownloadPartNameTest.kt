package com.kodastream.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadPartNameTest {
    @Test
    fun aDownloadIsWrittenUnderAPartName() {
        assertEquals("Title S01E02.part.mp4", DownloadLocations.partDisplayName("Title S01E02.mp4"))
        assertEquals("Title.part.mkv", DownloadLocations.partDisplayName("Title.mkv"))
    }

    @Test
    fun aNameWithoutAnExtensionStillGetsThePartMarker() {
        assertEquals("Title.part", DownloadLocations.partDisplayName("Title"))
        // A dot at the front is part of the name, not an extension separator.
        assertEquals(".hidden.part", DownloadLocations.partDisplayName(".hidden"))
    }
}
