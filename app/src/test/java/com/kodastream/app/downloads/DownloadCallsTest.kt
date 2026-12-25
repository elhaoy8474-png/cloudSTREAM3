package com.kodastream.app.downloads

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pause closes the calls of the download it belongs to. It must never reach anything
 * else: every client built from the app's base client shares one dispatcher, so
 * cancelling the dispatcher would also kill the other download and the player's stream.
 */
class DownloadCallsTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun cancellingOneDownloadLeavesTheOthersAlone() {
        val calls = DownloadCalls()
        var aClosed = false
        var bClosed = false
        calls.track("a") { aClosed = true }
        calls.track("b") { bClosed = true }

        calls.cancel("a")

        assertTrue(aClosed)
        assertFalse(bClosed)
        assertEquals(1, calls.openCount("b"))
    }

    @Test
    fun cancellingADownloadClosesEveryCallItOwns() {
        val calls = DownloadCalls()
        var first = false
        var second = false
        var other = false
        calls.track("a") { first = true }
        calls.track("a") { second = true }
        calls.track("b") { other = true }

        calls.cancel("a")

        assertTrue(first)
        assertTrue(second)
        assertFalse(other)
        assertEquals(0, calls.openCount("a"))
    }

    @Test
    fun anUntrackedCallIsForgotten() {
        val calls = DownloadCalls()
        val handle = calls.track("a") { }
        calls.untrack("a", handle)
        assertEquals(0, calls.openCount("a"))
    }

    @Test
    fun cancellingADownloadThatIsNotRunningDoesNothing() {
        val calls = DownloadCalls()
        calls.cancel("nothing-here")
        assertEquals(0, calls.openCount("nothing-here"))
    }

    @Test
    fun aRealTransferKeepsRunningWhenAnotherIsCancelled() {
        val payload = "x".repeat(1_000_000)
        repeat(2) {
            server.enqueue(
                MockResponse()
                    .setBody(payload)
                    .throttleBody(16 * 1024, 20, TimeUnit.MILLISECONDS),
            )
        }
        val client = OkHttpClient()
        val calls = DownloadCalls()
        val pool = Executors.newFixedThreadPool(2)
        val bothStarted = CountDownLatch(2)
        var keptError: Throwable? = null
        var cancelledError: Throwable? = null
        var keptBytes = 0

        fun run(id: String) {
            val call = client.newCall(Request.Builder().url(server.url("/$id")).build())
            val handle = calls.track(id) { call.cancel() }
            bothStarted.countDown()
            try {
                call.execute().use { response ->
                    val read = response.body!!.bytes().size
                    if (id == "kept") keptBytes = read
                }
            } catch (t: Throwable) {
                if (id == "kept") keptError = t else cancelledError = t
            } finally {
                calls.untrack(id, handle)
            }
        }

        val kept = pool.submit { run("kept") }
        val stopped = pool.submit { run("stopped") }
        bothStarted.await(5, TimeUnit.SECONDS)
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline &&
            (calls.openCount("kept") == 0 || calls.openCount("stopped") == 0)
        ) {
            Thread.sleep(10)
        }

        calls.cancel("stopped")
        kept.get(20, TimeUnit.SECONDS)
        stopped.get(20, TimeUnit.SECONDS)
        pool.shutdown()

        assertTrue("the cancelled transfer should have failed", cancelledError is IOException)
        assertTrue("the untouched transfer should not have failed: $keptError", keptError == null)
        assertEquals(payload.length, keptBytes)
    }
}
