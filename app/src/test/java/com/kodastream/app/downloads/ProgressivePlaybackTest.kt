package com.kodastream.app.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressivePlaybackTest {
    @Test
    fun aFinishedFileIsAlwaysPlayable() {
        assertTrue(progressivePlaybackSupported("episode.mp4", complete = true, boxes = emptyList()))
        assertTrue(progressivePlaybackSupported("episode.bin", complete = true, boxes = emptyList()))
    }

    @Test
    fun anMp4IsPlayableOnlyWhenItsIndexComesFirst() {
        assertTrue(progressivePlaybackSupported("episode.mp4", false, listOf("ftyp", "moov", "mdat")))
        assertFalse(progressivePlaybackSupported("episode.mp4", false, listOf("ftyp", "free", "mdat", "moov")))
        assertFalse(progressivePlaybackSupported("episode.mp4", false, emptyList()))
    }

    @Test
    fun aTransportStreamGrowsPlayable() {
        assertTrue(progressivePlaybackSupported("episode.ts", false, emptyList()))
        assertTrue(progressivePlaybackSupported("episode.mkv", false, emptyList()))
    }

    @Test
    fun anUnknownContainerIsNotGuessedAt() {
        assertFalse(progressivePlaybackSupported("episode.avi", false, listOf("moov")))
    }
}
