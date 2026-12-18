package com.kodastream.app.subtitles

import java.security.MessageDigest

/**
 * The name a translated subtitle is cached under: one file per source track
 * per target language, so the same episode is never translated twice and a
 * second language does not overwrite the first.
 */
object SubtitleCacheKey {

    /**
     * @param sourceIdentity what the source track is, usually its url plus its
     *   own language, so two tracks of one episode cannot share a cache file.
     * @param targetLanguage the language being translated into.
     */
    fun key(sourceIdentity: String, targetLanguage: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("v1|$sourceIdentity|$targetLanguage".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }
}
