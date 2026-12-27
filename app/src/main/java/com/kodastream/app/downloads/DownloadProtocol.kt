package com.kodastream.app.downloads

import java.security.MessageDigest

/**
 * Pure protocol decisions shared by the download engine and its regression tests.
 * Keep HTTP response validation here so a resume offset is never trusted on status
 * code alone and an HLS segment index is never trusted across changed playlist data.
 */
enum class ResumeAction {
    APPEND,
    RESTART_FROM_ZERO,
    ERROR
}

/**
 * Pure helper for deciding how to resume or start a direct download based on the
 * initial file offset and the server's HTTP response code.
 */
internal fun resumeDecision(startOffset: Long, responseCode: Int): ResumeAction {
    if (startOffset < 0L) return ResumeAction.ERROR
    return when {
        startOffset == 0L && (responseCode == 200 || responseCode == 206) -> ResumeAction.APPEND
        startOffset > 0L && responseCode == 206 -> ResumeAction.APPEND
        startOffset > 0L && responseCode == 200 -> ResumeAction.RESTART_FROM_ZERO
        else -> ResumeAction.ERROR
    }
}

internal data class ContentRange(val start: Long, val end: Long, val total: Long?) {
    val length: Long get() = end - start + 1L
}

internal fun parseContentRange(header: String?): ContentRange? {
    if (header.isNullOrBlank()) return null
    val match = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)
        .matchEntire(header.trim()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].takeUnless { it == "*" }?.toLongOrNull()
    if (match.groupValues[3] != "*" && total == null) return null
    if (end < start || (total != null && total <= end)) return null
    return ContentRange(start, end, total)
}

/**
 * A weak entity-tag cannot be used in If-Range: RFC 7233 forbids it, and a server that
 * follows the RFC ignores the whole header and answers 200 with the entire file - which
 * reads as "the file changed" and restarts a download that was fine. Only a strong tag
 * is worth sending.
 */
internal fun isStrongEtag(etag: String): Boolean =
    etag.isNotBlank() && !etag.trimStart().startsWith("W/")

/**
 * The validator to send back in If-Range on a resume: a strong ETag when the host gave
 * one, else Last-Modified, else nothing. A host that does not recognise the validator
 * answers 200 with the whole file instead of 206, which [resumeDecision] turns into a
 * restart from zero - so a validator we cannot trust is worse than none at all.
 */
internal fun ifRangeValue(etag: String, lastModified: String): String? = when {
    isStrongEtag(etag) -> etag
    lastModified.isNotBlank() -> lastModified
    else -> null
}

internal fun isExpectedContentRange(
    actual: ContentRange?,
    expectedStart: Long,
    expectedEnd: Long? = null,
    expectedTotal: Long? = null,
): Boolean {
    if (actual == null || actual.start != expectedStart) return false
    if (expectedEnd != null && actual.end != expectedEnd) return false
    if (expectedTotal != null && actual.total != expectedTotal) return false
    return actual.total == null || actual.end < actual.total
}

/**
 * A segment URL without its query string.
 *
 * The tokens on these CDNs are re-minted every time the link is refreshed, so the same
 * playlist looks different on every run. Hashing the query would call that a new playlist
 * and throw a half-downloaded episode away, which is exactly the "started from the
 * beginning" the user kept seeing.
 */
internal fun hlsCanonicalUrl(url: String): String = url.substringBefore('?').substringBefore('#')

internal fun hlsPlaylistKey(
    mediaSequence: Long,
    segmentUrls: List<String>,
    keyDescriptors: List<String> = emptyList(),
    initUrl: String? = null,
): String = hlsKey(
    mediaSequence = mediaSequence,
    segmentUrls = segmentUrls.map { hlsCanonicalUrl(it) },
    keyDescriptors = keyDescriptors,
    initUrl = initUrl?.let { hlsCanonicalUrl(it) },
)

private fun hlsKey(
    mediaSequence: Long,
    segmentUrls: List<String>,
    keyDescriptors: List<String>,
    initUrl: String?,
): String {
    if (segmentUrls.isEmpty()) return ""
    val canonical = buildString {
        append("sequence=").append(mediaSequence).append('\n')
        append("init=").append(initUrl.orEmpty()).append('\n')
        segmentUrls.forEachIndexed { index, url ->
            append(index).append('|').append(url).append('|')
            append(keyDescriptors.getOrNull(index).orEmpty()).append('\n')
        }
    }
    return MessageDigest.getInstance("SHA-256")
        .digest(canonical.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
}

