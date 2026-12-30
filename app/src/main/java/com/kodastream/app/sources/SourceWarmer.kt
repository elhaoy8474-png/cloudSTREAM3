package com.kodastream.app.sources

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.kodastream.app.data.AppPrefs
import com.kodastream.app.engine.Engine
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The one place the app resolves a title's servers.
 *
 * The detail page warms the list while he is still reading it, so the download
 * card and the player read a resolved list instead of starting the extraction
 * after the tap. Everything here degrades to the old behaviour: no cached list
 * means a live lookup, exactly as before.
 */
object SourceWarmer {
    /** How long a resolved list may be reused. A provider link expires on its own. */
    const val TTL_MS: Long = SOURCE_TTL_MS

    /** Refresh a list he may still tap shortly before it goes stale. */
    const val REFRESH_MS: Long = SOURCE_TTL_MS * 3 / 4

    private const val DEFAULT_LINK_TIMEOUT_MS = 120_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    @Volatile private var engine: SourceWarmEngine? = null
    @Volatile private var appContext: Context? = null

    /** Called once from app startup, before any screen can ask for sources. */
    fun install(context: Context) {
        synchronized(lock) {
            if (engine != null) return
            val app = context.applicationContext ?: return
            appContext = app
            val cache = SourceWarmCache(File(app.filesDir, "source-warm"))
            engine = SourceWarmEngine(cache, scope, loader = ::load)
        }
    }

    /**
     * A list already in memory, for a caller on the UI thread that must draw on
     * its first frame. Null is a miss, not an error.
     */
    fun peek(apiName: String, data: String): ResolvedSources? =
        engine?.peek(SourceWarmEngine.SourceRequest(apiName, data))?.toResolved()

    /** The sources for one episode or film: memory, then disk, then the provider. */
    suspend fun resolve(
        apiName: String,
        data: String,
        useCache: Boolean = true,
    ): Result<ResolvedSources> {
        val request = SourceWarmEngine.SourceRequest(apiName, data)
        engine?.let { return it.resolve(request, useCache) }
        // Before startup installed the cache: still answer, just without it.
        return try {
            Result.success(load(request))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Resolve in the background for a title he is likely to tap. Returns false
     * when nothing was started, which is the normal answer once a list is warm.
     */
    fun warm(apiName: String, data: String, refreshAfterMs: Long = REFRESH_MS): Boolean {
        val engine = engine ?: return false
        if (!backgroundAllowed()) return false
        return engine.warm(SourceWarmEngine.SourceRequest(apiName, data), refreshAfterMs)
    }

    /** Keep what the player just resolved, so the download card opens filled in. */
    fun remember(
        apiName: String,
        data: String,
        links: List<ExtractorLink>,
        subtitles: List<SubtitleFile>,
    ) {
        val engine = engine ?: return
        val playable = links.filter { it.isPlayableSource() }.sortedByDescending { it.quality }
        if (playable.isEmpty()) return
        val resolved = ResolvedSources(
            links = playable.map { it.toSourceLink() },
            subtitles = subtitles.map { it.toSourceSubtitle() },
        )
        scope.launch {
            engine.remember(SourceWarmEngine.SourceRequest(apiName, data), resolved)
        }
    }

    /**
     * His data-saving setting is the rule: when downloads are set to wait for
     * Wi-Fi, background lookups wait with them instead of spending mobile data.
     * A lookup he asked for himself is never held back by this.
     */
    fun backgroundAllowed(): Boolean {
        val context = appContext ?: return false
        if (!AppPrefs.downloadWifiOnly(context)) return true
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * The provider call itself, unchanged in behaviour from the three places
     * that used to run it by hand: guarded, off the main thread, and thread-safe
     * because providers fire their extractor callbacks from several threads.
     */
    private suspend fun load(request: SourceWarmEngine.SourceRequest): ResolvedSources {
        val api = Engine.provider(request.apiName)
            ?: throw IllegalStateException("Provider \"${request.apiName}\" is not loaded")
        val links = Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val subtitles = Collections.synchronizedList(mutableListOf<SubtitleFile>())
        Engine.guarded(api.loadLinksTimeoutMs ?: DEFAULT_LINK_TIMEOUT_MS) {
            api.loadLinks(
                request.data,
                false,
                { sub -> runCatching { subtitles.add(sub) } },
                { link -> runCatching { links.add(link) } },
            )
        }.getOrThrow()
        // Snapshot: late extractors may keep appending after loadLinks returned.
        val playable = synchronized(links) { links.toList() }
            .filter { it.isPlayableSource() }
            .sortedByDescending { it.quality }
        val subSnapshot = synchronized(subtitles) { subtitles.toList() }
        return ResolvedSources(
            links = playable.map { it.toSourceLink() },
            subtitles = subSnapshot.map { it.toSourceSubtitle() },
        )
    }
}
