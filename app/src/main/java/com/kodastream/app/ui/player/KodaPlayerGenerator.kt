package com.kodastream.app.ui.player

import android.net.Uri
import com.kodastream.app.engine.Engine
import com.kodastream.app.sources.SourceWarmer
import com.kodastream.app.sources.toExtractorLink
import com.kodastream.app.sources.toSubtitleFile
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.ui.player.ExtractorUri
import com.lagradost.cloudstream3.ui.player.PlayerSubtitleHelper
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.VideoGenerator
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType

/** Feeds the ported CloudStream player links from Koda's provider engine. */
class KodaPlayerGenerator(
    episodes: List<ResultEpisode>,
    private val offlineSubtitles: List<SubtitleData> = emptyList(),
    override val response: LoadResponse? = null,
) : VideoGenerator<ResultEpisode>(episodes) {
    override val hasCache = false
    override val canSkipLoading = true
    override fun getId(index: Int): Int? = videos.getOrNull(index)?.id

    override suspend fun generateLinks(
        clearCache: Boolean,
        sourceTypes: Set<ExtractorLinkType>,
        callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
        subtitleCallback: (SubtitleData) -> Unit,
        offset: Int,
        isCasting: Boolean,
    ): Boolean {
        val episode = videos.getOrNull(offset) ?: return false
        offlineSubtitles.forEach(subtitleCallback)

        if (episode.data.startsWith("content://") || episode.data.startsWith("file://")) {
            callback(
                null to ExtractorUri(
                    uri = Uri.parse(episode.data),
                    name = episode.name ?: episode.headerName,
                    id = episode.id,
                    episode = episode.episode,
                    season = episode.season,
                )
            )
            return true
        }

        if (episode.data.isEmpty() || episode.data == "[]" || episode.data == "about:blank") return false

        val provider = Engine.provider(episode.apiName)
            ?: throw IllegalStateException("Provider \"${episode.apiName}\" is not loaded")

        // A list resolved moments ago - by the detail page, the download card, or
        // this player a minute earlier - is used as it is, so playback starts
        // without waiting on the extractors again. A reload (clearCache), a cast
        // and any miss fall through to the live resolve below.
        if (!clearCache && !isCasting) {
            val warm = SourceWarmer.peek(episode.apiName, episode.data)
            if (warm != null && warm.links.isNotEmpty()) {
                warm.subtitles.forEach { subtitle ->
                    subtitleCallback(PlayerSubtitleHelper.getSubtitleData(subtitle.toSubtitleFile()))
                }
                warm.links.forEach { link -> callback(link.toExtractorLink() to null) }
                return true
            }
        }

        // Thread-safe for the same reason the download card is: providers fire
        // these callbacks from several extractor threads at once.
        val resolved = java.util.Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val resolvedSubs = java.util.Collections.synchronizedList(mutableListOf<SubtitleFile>())
        val loaded = Engine.guarded(provider.loadLinksTimeoutMs ?: 120_000L) {
            provider.loadLinks(
                episode.data,
                isCasting,
                { file ->
                    runCatching { resolvedSubs.add(file) }
                    subtitleCallback(PlayerSubtitleHelper.getSubtitleData(file))
                },
                { link ->
                    runCatching { resolved.add(link) }
                    callback(link to null)
                },
            )
        }.getOrThrow()

        // Keep what the player just resolved, so the download card for the same
        // episode opens without another extraction round.
        SourceWarmer.remember(
            episode.apiName,
            episode.data,
            synchronized(resolved) { resolved.toList() },
            synchronized(resolvedSubs) { resolvedSubs.toList() },
        )
        return loaded
    }
}
