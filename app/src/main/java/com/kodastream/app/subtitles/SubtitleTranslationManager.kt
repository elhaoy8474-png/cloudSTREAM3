package com.kodastream.app.subtitles

import android.content.Context
import androidx.media3.common.MimeTypes
import com.kodastream.app.R
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * One place that turns a subtitle track into a translated one.
 *
 * The order is: cache, then download, then parse, then translate, then write.
 * A cached translation never touches the network or the translator, and a
 * subtitle that cannot be parsed is reported as such instead of being replaced
 * with a guess.
 */
class SubtitleTranslationManager(context: Context) {

    private val appContext = context.applicationContext
    private val store = TranslatedSubtitleStore(appContext)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    sealed interface Outcome {
        /** The track to play; [cached] is true when it came from disk. */
        data class Ready(val track: SubtitleData, val cached: Boolean) : Outcome

        /** The source could not be read or parsed; [reason] is for the player's message. */
        data class Failed(val reason: Failure) : Outcome
    }

    enum class Failure { SOURCE_UNAVAILABLE, UNREADABLE_FORMAT, NOTHING_TO_TRANSLATE, TRANSLATION_FAILED }

    fun cacheKey(source: SubtitleData, targetLanguage: String): String =
        SubtitleCacheKey.key(identity(source), targetLanguage)

    fun cachedTrack(source: SubtitleData, targetLanguage: String): SubtitleData? {
        val key = cacheKey(source, targetLanguage)
        if (!store.exists(key)) return null
        return trackFor(store.file(key), targetLanguage)
    }

    suspend fun translate(
        source: SubtitleData,
        targetLanguage: String,
        onProgress: (Float) -> Unit = {},
    ): Outcome = withContext(Dispatchers.IO) {
        val key = cacheKey(source, targetLanguage)
        cachedTrack(source, targetLanguage)?.let { return@withContext Outcome.Ready(it, cached = true) }

        val raw = readSource(source) ?: return@withContext Outcome.Failed(Failure.SOURCE_UNAVAILABLE)
        val parsed = SubtitleParser.parse(raw) ?: return@withContext Outcome.Failed(Failure.UNREADABLE_FORMAT)
        if (SubtitleTranslationPlan.pending(parsed).isEmpty()) {
            return@withContext Outcome.Failed(Failure.NOTHING_TO_TRANSLATE)
        }

        val translated = runCatching {
            SubtitleTranslator(appContext).translate(
                parsed = parsed,
                targetLanguage = targetLanguage,
                sourceLanguage = source.getIETF_tag(),
                onProgress = onProgress,
            )
        }.getOrNull() ?: return@withContext Outcome.Failed(Failure.TRANSLATION_FAILED)

        val text = SubtitleWriter.write(parsed, SubtitleTranslationPlan.apply(parsed, translated))
        val file = store.write(key, text)
        Outcome.Ready(trackFor(file, targetLanguage), cached = false)
    }

    /** The track the player is handed: a normal subtitle, marked as a translation. */
    private fun trackFor(file: File, targetLanguage: String): SubtitleData {
        val label = appContext.getString(R.string.subtitle_translated_track, languageName(targetLanguage))
        return SubtitleData(
            originalName = label,
            nameSuffix = "",
            url = file.toURI().toString(),
            origin = SubtitleOrigin.DOWNLOADED_FILE,
            mimeType = MimeTypes.APPLICATION_SUBRIP,
            headers = emptyMap(),
            languageCode = targetLanguage,
        )
    }

    private fun languageName(tag: String): String = runCatching {
        java.util.Locale.forLanguageTag(tag).getDisplayLanguage(java.util.Locale.getDefault())
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: tag

    /** The source track's text, from disk when it is a local file, else over http. */
    private fun readSource(source: SubtitleData): String? = runCatching {
        val url = source.getFixedUrl()
        if (url.startsWith("file://")) {
            File(java.net.URI(url)).takeIf { it.isFile }?.readText()
        } else {
            val request = Request.Builder()
                .url(url)
                .apply { source.headers.forEach { (key, value) -> addHeader(key, value) } }
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()
            }
        }
    }.getOrNull()

    /** What identifies the source track in the cache key. */
    private fun identity(source: SubtitleData): String =
        "${source.getFixedUrl()}|${source.languageCode ?: source.originalName}"
}
