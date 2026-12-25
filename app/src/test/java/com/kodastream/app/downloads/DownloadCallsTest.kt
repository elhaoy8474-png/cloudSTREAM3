package com.kodastream.app.downloads

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Timeout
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

    private class FakeCall : Call {
        var cancelled = false
        override fun request(): Request = Request.Builder().url("https://example.com/").build()
        override fun execute(): Response = throw UnsupportedOperationException()
        override fun enqueue(responseCallback: Callback) = throw UnsupportedOperationException()
        override fun cancel() {
            cancelled = true
        }
        override fun isExecuted(): Boolean = false
        override fun isCanceled(): Boolean = cancelled
        override fun timeout(): Timeout = Timeout.NONE
        override fun clone(): Call = FakeCall()
    }

    @Test
    fun cancellingOneDownloadLeavesTheOthersAlone() {
        val calls = DownloadCalls()
        val a = FakeCall()
        val b = FakeCall()
        calls.track("a", a)
        calls.track("b", b)

        calls.cancel("a")

        assertTrue(a.cancelled)
        assertFalse(b.cancelled)
        assertEquals(1, calls.openCount("b"))
    }

    @Test
    fun cancellingADownloadClosesEveryCallItOwns() {
        val calls = DownloadCalls()
        val first = FakeCall()
        val second = FakeCall()
        val other = FakeCall()
        calls.track("a", first)
        calls.track("a", second)
        calls.track("b", other)

        calls.cancel("a")

        assertTrue(first.cancelled)
        assertTrue(second.cancelled)
        assertFalse(other.cancelled)
        assertEquals(0, calls.openCount("a"))
    }

    @Test
    fun anUntrackedCallIsForgotten() {
        val calls = DownloadCalls()
        val call = FakeCall()
        calls.track("a", call)
        calls.untrack("a", call)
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

        fun run(id: String) {
            val call = client.newCall(Request.Builder().url(server.url("/$id")).build())
            calls.track(id, call)
            bothStarted.countDown()
            try {
                call.execute().use { response -> response.body!!.bytes().size }
            } catch (t: Throwable) {
                if (id == "kept") keptError = t else cancelledError = t
            } finally {
                calls.untrack(id, call)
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
    }
}
