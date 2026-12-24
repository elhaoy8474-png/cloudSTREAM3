package com.kodastream.app.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostBreakerTest {

    @Test
    fun hostOfStripsWwwAndLowercases() {
        assertEquals("example.com", HostBreaker.hostOf("https://WWW.Example.com/a/b.m3u8?x=1"))
        assertEquals("cdn.example.net", HostBreaker.hostOf("https://cdn.example.net/file.mp4"))
        assertEquals("", HostBreaker.hostOf("not a url"))
    }

    @Test
    fun breakerOpensAfterThreeConsecutiveFailuresAndSucceedClosesIt() {
        val host = "breaker-test.example"
        HostBreaker.succeed(host)
        assertEquals(0L, HostBreaker.remaining(host))

        HostBreaker.fail(host)
        HostBreaker.fail(host)
        assertEquals(0L, HostBreaker.remaining(host))

        HostBreaker.fail(host)
        assertTrue(HostBreaker.remaining(host) > 0L)

        HostBreaker.succeed(host)
        assertEquals(0L, HostBreaker.remaining(host))
    }

    @Test
    fun succeedResetsTheFailureCount() {
        val host = "breaker-reset.example"
        HostBreaker.succeed(host)
        HostBreaker.fail(host)
        HostBreaker.fail(host)
        HostBreaker.succeed(host)
        HostBreaker.fail(host)
        HostBreaker.fail(host)
        assertEquals(0L, HostBreaker.remaining(host))
    }
}
