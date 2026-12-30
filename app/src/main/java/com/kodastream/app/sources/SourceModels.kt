package com.kodastream.app.sources

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.serialization.Serializable

/**
 * One playable link in a shape that survives being written to disk.
 *
 * The library's [ExtractorLink] cannot be stored as-is (it carries a cached
 * video size and a class hierarchy), so a resolved list is flattened to these
 * plain values and rebuilt when it is read back.
 */
@Serializable
data class SourceLink(
    val name: String,
    val url: String,
    /** The [ExtractorLinkType] name as text, so an unknown value cannot break a read. */
    val type: String,
    val quality: Int,
    val referer: String = "",
    val headers: Map<String, String> = emptyMap(),
)

/** One subtitle file in the same shape. */
@Serializable
data class SourceSubtitle(
    val lang: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
)

/** What one provider's `loadLinks()` produced for one episode or film. */
data class ResolvedSources(
    val links: List<SourceLink> = emptyList(),
    val subtitles: List<SourceSubtitle> = emptyList(),
)

/** The stored form: what was resolved, for which title, and when. */
@Serializable
internal data class CachedSources(
    val version: Int,
    val key: String,
    val apiName: String,
    val resolvedAtMs: Long,
    val links: List<SourceLink> = emptyList(),
    val subtitles: List<SourceSubtitle> = emptyList(),
) {
    fun toResolved(): ResolvedSources = ResolvedSources(links = links, subtitles = subtitles)
}

/** Only these two can be played or downloaded; DASH, torrent and magnet never reach a card. */
internal fun ExtractorLink.isPlayableSource(): Boolean =
    type == ExtractorLinkType.VIDEO || type == ExtractorLinkType.M3U8

internal fun ExtractorLink.toSourceLink(): SourceLink = SourceLink(
    name = name,
    url = url,
    type = type.name,
    quality = quality,
    referer = referer,
    headers = headers,
)

internal fun SubtitleFile.toSourceSubtitle(): SourceSubtitle = SourceSubtitle(
    lang = lang,
    url = url,
    headers = headers.orEmpty(),
)

internal fun extractorTypeOf(raw: String): ExtractorLinkType =
    runCatching { ExtractorLinkType.valueOf(raw) }.getOrDefault(ExtractorLinkType.VIDEO)

/** The library's link again, with the headers and referer the provider asked for. */
internal suspend fun SourceLink.toExtractorLink(): ExtractorLink {
    val link = newExtractorLink(
        source = name,
        name = name,
        url = url,
        type = extractorTypeOf(type),
    )
    link.referer = referer
    link.quality = quality
    link.headers = headers
    return link
}

internal suspend fun SourceSubtitle.toSubtitleFile(): SubtitleFile {
    val file = newSubtitleFile(lang = lang, url = url)
    if (headers.isNotEmpty()) file.headers = headers
    return file
}
