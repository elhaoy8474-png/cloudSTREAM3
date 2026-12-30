package com.kodastream.app.sources

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules that make the source list instant without hammering the provider:
 * one lookup per title in flight, the cache answered first, and a failure never
 * being remembered as an answer.
 */
class SourceWarmEngineTest {

    private fun sources(name: String = "server 1") = ResolvedSources(
        links = listOf(
            SourceLink(
                name = name,
                url = "https://cdn.example/$name.mp4",
                type = "VIDEO",
                quality = 720,
            ),
        ),
    )

    private fun request(data: String = "ep1") =
        SourceWarmEngine.SourceRequest(apiName = "provider", data = data)

    @Test
    fun oneLookupPerTitleEvenWhenTwoCallersAskAtOnce() = runBlocking {
        val calls = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()
        val now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            loader = {
                calls.incrementAndGet()
                release.await()
                sources()
            },
        )

        val first = async { engine.resolve(request()) }
        val second = async { engine.resolve(request()) }
        // Give both callers time to reach the loader before letting it finish.
        delay(100)
        release.complete(Unit)
        val results = listOf(first.await(), second.await())

        assertEquals(1, calls.get())
        assertTrue(results.all { it.isSuccess })
    }

    @Test
    fun aSecondLookupIsAnsweredFromTheCache() = runBlocking {
        val calls = AtomicInteger(0)
        val now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            loader = { calls.incrementAndGet(); sources() },
        )

        engine.resolve(request())
        val again = engine.resolve(request())

        assertEquals(1, calls.get())
        assertTrue(again.isSuccess)
        assertEquals("server 1", again.getOrNull()?.links?.first()?.name)
    }

    @Test
    fun anExpiredListIsLookedUpAgain() = runBlocking {
        val calls = AtomicInteger(0)
        var now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }, ttlMs = 60_000),
            scope = this,
            clock = { now },
            loader = { calls.incrementAndGet(); sources() },
        )

        engine.resolve(request())
        now += 60_001
        engine.resolve(request())

        assertEquals(2, calls.get())
    }

    @Test
    fun askingAgainBypassesTheCache() = runBlocking {
        val calls = AtomicInteger(0)
        val now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            loader = { calls.incrementAndGet(); sources() },
        )

        engine.resolve(request())
        engine.resolve(request(), useCache = false)

        assertEquals(2, calls.get())
    }

    @Test
    fun aFailureIsNotRemembered() = runBlocking {
        val calls = AtomicInteger(0)
        val now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            loader = {
                if (calls.incrementAndGet() == 1) throw IllegalStateException("provider is down")
                sources()
            },
        )

        val failed = engine.resolve(request())
        val retried = engine.resolve(request())

        assertTrue(failed.isFailure)
        assertTrue(retried.isSuccess)
        assertEquals(2, calls.get())
    }

    @Test
    fun anEmptyAnswerCountsAsAFailureAndIsNotCached() = runBlocking {
        val calls = AtomicInteger(0)
        val now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            loader = { calls.incrementAndGet(); ResolvedSources() },
        )

        val result = engine.resolve(request())

        assertTrue(result.isFailure)
        engine.resolve(request())
        assertEquals(2, calls.get())
    }

    @Test
    fun warmingDoesNothingWhenTheListIsStillFresh() = runBlocking {
        val now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            loader = { sources() },
        )
        engine.resolve(request())

        assertFalse(engine.warm(request()))
    }

    @Test
    fun warmingFillsTheCacheForTheNextTap() = runBlocking {
        val calls = AtomicInteger(0)
        val now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            loader = { calls.incrementAndGet(); sources("warm server") },
        )

        assertTrue(engine.warm(request()))
        // A lookup he waits on joins the warm one instead of starting a second.
        val result = engine.resolve(request())

        assertEquals(1, calls.get())
        assertEquals("warm server", result.getOrNull()?.links?.first()?.name)
        assertNotNull(engine.peek(request()))
    }

    @Test
    fun warmingRefreshesAListThatIsAboutToGoStale() = runBlocking {
        val calls = AtomicInteger(0)
        var now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            loader = { calls.incrementAndGet(); sources() },
        )
        engine.resolve(request())

        // Still inside the refresh window: nothing to do.
        assertFalse(engine.warm(request(), refreshAfterMs = 60_000))
        // Past it: resolve again, so the list he taps on is not about to expire.
        now += 60_001
        assertTrue(engine.warm(request(), refreshAfterMs = 60_000))
        delay(100)

        assertEquals(2, calls.get())
    }

    @Test
    fun onlySoManyWarmsAreQueuedAtOnce() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val now = 1_000L
        val engine = SourceWarmEngine(
            cache = SourceWarmCache(null, clock = { now }),
            scope = this,
            clock = { now },
            maxPendingWarms = 1,
            loader = { release.await(); sources() },
        )

        assertTrue(engine.warm(request("ep1")))
        assertFalse(engine.warm(request("ep2")))

        release.complete(Unit)
        delay(100)
    }
}
