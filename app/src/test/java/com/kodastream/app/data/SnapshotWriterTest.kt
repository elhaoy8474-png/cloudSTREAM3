package com.kodastream.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SnapshotWriterTest {

    @Test
    fun writesInSubmissionOrderAllLand() {
        val writer = SnapshotWriter()
        val landed = mutableListOf<Long>()
        val first = writer.ticket()
        val second = writer.ticket()
        writer.write(first) { landed.add(first) }
        writer.write(second) { landed.add(second) }
        assertEquals(listOf(first, second), landed)
    }

    @Test
    fun anOlderWriteThatFinishesLateIsDropped() {
        // The download list said DOWNLOADING, then PAUSED. If the older snapshot landed
        // last the app would reload DOWNLOADING and start the file again by itself.
        val writer = SnapshotWriter()
        val landed = mutableListOf<String>()
        val downloading = writer.ticket()
        val paused = writer.ticket()
        writer.write(paused) { landed.add("paused") }
        writer.write(downloading) { landed.add("downloading") }
        assertEquals(listOf("paused"), landed)
    }

    @Test
    fun aWriteWithTheSameTicketStillLands() {
        val writer = SnapshotWriter()
        var writes = 0
        val ticket = writer.ticket()
        writer.write(ticket) { writes++ }
        writer.write(ticket) { writes++ }
        assertEquals(2, writes)
    }
}
