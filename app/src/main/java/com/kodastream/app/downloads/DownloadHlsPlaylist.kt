package com.kodastream.app.downloads

import java.net.URI

/** A single inclusive byte interval within a media resource. */
internal data class HlsByteRange(val length: Long, val offset: Long) {
    init {
        require(length > 0L) { "HLS byte-range length must be positive" }
        require(offset >= 0L) { "HLS byte-range offset cannot be negative" }
        require(offset <= Long.MAX_VALUE - length) { "HLS byte-range end overflows" }
    }

    val endInclusive: Long get() = offset + length - 1L
    val endExclusive: Long get() = offset + length
    val httpHeader: String get() = "bytes=$offset-$endInclusive"
}

internal data class HlsMediaSegment(val url: String, val byteRange: HlsByteRange?)
internal data class HlsMediaMap(val url: String, val byteRange: HlsByteRange?)
internal data class HlsByteRangePlaylist(
    val segments: List<HlsMediaSegment>,
    val initMap: HlsMediaMap?,
)

/**
 * Parses RFC 8216 EXT-X-BYTERANGE and EXT-X-MAP BYTERANGE attributes.
 * An omitted media-segment offset is only legal when the immediately preceding
 * media segment is a sub-range of the same resolved resource.
 */
internal fun parseHlsByteRangePlaylist(playlistText: String, baseUrl: String): HlsByteRangePlaylist {
    val segments = ArrayList<HlsMediaSegment>()
    var previousSegmentRange: Pair<String, Long>? = null
    val previousMapEndByResource = HashMap<String, Long>()
    var pendingRange: String? = null
    var initMap: HlsMediaMap? = null

    for (line in playlistText.lineSequence()) {
        val trimmed = line.trim()
        when {
            trimmed.startsWith("#EXT-X-BYTERANGE:") -> {
                pendingRange = trimmed.substringAfter(':').trim()
            }
            trimmed.startsWith("#EXT-X-MAP:") && initMap == null -> {
                val attributes = trimmed.substringAfter(':')
                val uri = hlsAttribute(attributes, "URI")
                    ?: throw IllegalArgumentException("EXT-X-MAP is missing URI")
                val absoluteUrl = resolveHlsUri(baseUrl, uri)
                val rangeValue = hlsAttribute(attributes, "BYTERANGE")
                val range = rangeValue?.let {
                    val parsed = parseHlsByteRange(it, previousMapEndByResource[absoluteUrl])
                        ?: throw IllegalArgumentException("Invalid EXT-X-MAP BYTERANGE")
                    previousMapEndByResource[absoluteUrl] = parsed.endExclusive
                    parsed
                }
                initMap = HlsMediaMap(absoluteUrl, range)
            }
            trimmed.isNotEmpty() && !trimmed.startsWith("#") -> {
                val absoluteUrl = resolveHlsUri(baseUrl, trimmed)
                val implicitOffset = previousSegmentRange
                    ?.takeIf { it.first == absoluteUrl }
                    ?.second
                val range = pendingRange?.let {
                    parseHlsByteRange(it, implicitOffset)
                        ?: throw IllegalArgumentException("Invalid EXT-X-BYTERANGE for $absoluteUrl")
                }
                segments += HlsMediaSegment(absoluteUrl, range)
                previousSegmentRange = range?.let { absoluteUrl to it.endExclusive }
                pendingRange = null
            }
        }
    }

    if (pendingRange != null) {
        throw IllegalArgumentException("EXT-X-BYTERANGE has no following media URI")
    }
    return HlsByteRangePlaylist(segments, initMap)
}

internal fun parseHlsByteRange(value: String, implicitOffset: Long? = null): HlsByteRange? {
    val match = Regex("^(\\d+)(?:@(\\d+))?$").matchEntire(value.trim()) ?: return null
    val length = match.groupValues[1].toLongOrNull() ?: return null
    val offset = if (match.groupValues[2].isNotEmpty()) {
        match.groupValues[2].toLongOrNull()
    } else {
        implicitOffset
    } ?: return null
    if (length <= 0L || offset < 0L || offset > Long.MAX_VALUE - length) return null
    return HlsByteRange(length, offset)
}

private fun hlsAttribute(attributes: String, name: String): String? =
    Regex("(?:^|,)\\s*$name\\s*=\\s*\"([^\"]*)\"")
        .find(attributes)?.groupValues?.get(1)

private fun resolveHlsUri(baseUrl: String, reference: String): String = try {
    URI(baseUrl).resolve(reference).toString()
} catch (error: Exception) {
    throw IllegalArgumentException("Invalid HLS resource URI: $reference", error)
}
