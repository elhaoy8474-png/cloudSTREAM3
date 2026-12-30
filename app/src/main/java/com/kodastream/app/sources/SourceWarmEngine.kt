package com.kodastream.app.sources

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** What one attempt at resolving a title produced. */
internal sealed interface SourceOutcome {
    data class Ready(val sources: ResolvedSources) : SourceOutcome
    data class Failed(val error: Throwable) : SourceOutcome
}

internal fun SourceOutcome.toResult(): Result<ResolvedSources> = when (this) {
    is SourceOutcome.Ready -> Result.success(sources)
    is SourceOutcome.Failed -> Result.failure(error)
}

/**
 * Cache-first resolution with one lookup per title in flight.
 *
 * The rule that matters: two callers asking for the same episode at the same
 * moment (the card opening while the page is still warming it) share a single
 * provider call and get the same answer. Background warming runs on its own
 * gate, so it can never push a lookup he is waiting on behind it.
 */
internal class SourceWarmEngine(
    private val cache: SourceWarmCache,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    foregroundConcurrency: Int = SOURCE_FOREGROUND_CONCURRENCY,
    backgroundConcurrency: Int = SOURCE_BACKGROUND_CONCURRENCY,
    private val maxPendingWarms: Int = SOURCE_MAX_PENDING_WARMS,
    private val loader: suspend (SourceRequest) -> ResolvedSources,
) {
    /** One title's sources: the provider plus the `data` string its `loadLinks()` wants. */
    data class SourceRequest(val apiName: String, val data: String) {
        val key: String get() = apiName + "|" + data
    }

    private val foregroundGate = Semaphore(foregroundConcurrency)
    private val backgroundGate = Semaphore(backgroundConcurrency)
    private val inflight = ConcurrentHashMap<String, Deferred<SourceOutcome>>()
    private val pendingWarms = AtomicInteger(0)

    /** Memory only, so a caller on the UI thread pays nothing for a miss. */
    fun peek(request: SourceRequest): CachedSources? = cache.inMemory(request.key)

    /**
     * The list for [request], from the cache when it is still fresh.
     * [useCache] false is the "try again" path: he asked for the servers again,
     * so the provider is asked again.
     */
    suspend fun resolve(request: SourceRequest, useCache: Boolean = true): Result<ResolvedSources> {
        if (useCache) {
            cache.inMemory(request.key)?.let { return Result.success(it.toResolved()) }
            // A list stored by an earlier visit, read off the main thread.
            withContext(Dispatchers.IO) { cache.peek(request.key) }?.let { stored ->
                return Result.success(stored.toResolved())
            }
            // A warm that was already in flight can land while the disk is read.
            // Without this second look we would ask the provider again for a list
            // that arrived a moment ago, which is the tap-after-warm double load.
            cache.inMemory(request.key)?.let { return Result.success(it.toResolved()) }
        }
        val job = inflight[request.key] ?: run {
            val created = newJob(request, request.key, foregroundGate)
            val existing = inflight.putIfAbsent(request.key, created)
            if (existing != null) {
                // Another caller got there first: drop ours, join theirs.
                created.cancel()
                existing
            } else {
                created
            }
        }
        job.start()
        return job.await().toResult()
    }

    /**
     * Resolve in the background, unless this title is already fresh, already
     * being resolved, or too many warms are already queued. [refreshAfterMs]
     * is how old a cached list may be before it is worth resolving again, which
     * is what keeps a page he sits on for a while still instant.
     */
    fun warm(request: SourceRequest, refreshAfterMs: Long = SOURCE_TTL_MS): Boolean {
        cache.inMemory(request.key)?.let { cached ->
            if (clock() - cached.resolvedAtMs < refreshAfterMs) return false
        }
        if (inflight.containsKey(request.key)) return false
        if (pendingWarms.get() >= maxPendingWarms) return false
        pendingWarms.incrementAndGet()
        val job = scope.async(start = CoroutineStart.LAZY) {
            try {
                // A list an earlier visit left on disk counts as done.
                val stored = withContext(Dispatchers.IO) { cache.peek(request.key) }
                if (stored != null && clock() - stored.resolvedAtMs < refreshAfterMs) {
                    SourceOutcome.Ready(stored.toResolved())
                } else {
                    load(request, backgroundGate)
                }
            } finally {
                pendingWarms.decrementAndGet()
            }
        }
        val running = inflight.putIfAbsent(request.key, job)
        if (running != null) {
            // Someone else started it between the check and the insert.
            pendingWarms.decrementAndGet()
            job.cancel()
            return false
        }
        job.invokeOnCompletion { inflight.remove(request.key, job) }
        job.start()
        return true
    }

    /** Store a list resolved elsewhere, for example by the player. */
    fun remember(request: SourceRequest, resolved: ResolvedSources) {
        if (resolved.links.isEmpty()) return
        cache.put(stored(request, resolved))
    }

    private fun newJob(
        request: SourceRequest,
        key: String,
        gate: Semaphore,
    ): Deferred<SourceOutcome> {
        val job = scope.async(start = CoroutineStart.LAZY) { load(request, gate) }
        job.invokeOnCompletion { inflight.remove(key, job) }
        return job
    }

    private suspend fun load(request: SourceRequest, gate: Semaphore): SourceOutcome =
        try {
            val resolved = gate.withPermit { loader(request) }
            if (resolved.links.isEmpty()) {
                // An empty answer is a failure, not a cached nothing: the card
                // must still say so and offer a retry.
                SourceOutcome.Failed(IllegalStateException("This source returned no playable links"))
            } else {
                cache.put(stored(request, resolved))
                SourceOutcome.Ready(resolved)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            SourceOutcome.Failed(t)
        }

    private fun stored(request: SourceRequest, resolved: ResolvedSources) = CachedSources(
        version = SOURCE_CACHE_VERSION,
        key = request.key,
        apiName = request.apiName,
        resolvedAtMs = clock(),
        links = resolved.links,
        subtitles = resolved.subtitles,
    )
}

internal const val SOURCE_FOREGROUND_CONCURRENCY: Int = 2
internal const val SOURCE_BACKGROUND_CONCURRENCY: Int = 1

/**
 * One page queues at most nine warm titles (a film, or eight episodes of the
 * season on screen), so the cap sits just above that: everything a page asks
 * for is queued, and a run of pages cannot pile up without bound.
 */
internal const val SOURCE_MAX_PENDING_WARMS: Int = 12
