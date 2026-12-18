package com.kodastream.app.subtitles

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Translates a subtitle on the device with ML Kit: no API key, no per-line
 * cost, and the text never leaves the phone once the language model is on it.
 *
 * Only lines that carry words are sent; everything else is copied through by
 * [SubtitleTranslationPlan]. Lines are translated in order so the rebuilt cue
 * keeps its shape, and the caller gets progress for the wait.
 */
class SubtitleTranslator(context: Context) {

    /**
     * @param sourceLanguage a BCP-47 tag when the track knows its own language;
     *   null lets ML Kit identify it, which is what an unlabelled track needs.
     * @return cue index to translated text, for every cue that was translated.
     */
    suspend fun translate(
        parsed: ParsedSubtitle,
        targetLanguage: String,
        sourceLanguage: String?,
        onProgress: (Float) -> Unit = {},
    ): Map<Int, String> {
        val pending = SubtitleTranslationPlan.pending(parsed)
        if (pending.isEmpty()) return emptyMap()

        val translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setTargetLanguage(targetLanguage)
                .apply {
                    val source = mlKitLanguage(sourceLanguage)
                    if (source != null) setSourceLanguage(source)
                }
                .build()
        )
        try {
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            val total = pending.sumOf { cue ->
                cue.text.split("\n").count { SubtitleTextPolicy.isTranslatable(it) }
            }
            var done = 0
            val out = LinkedHashMap<Int, String>(pending.size)
            pending.forEach { cue ->
                val lines = cue.text.split("\n").map { line ->
                    if (!SubtitleTextPolicy.isTranslatable(line)) {
                        line
                    } else {
                        val translated = translator.translate(line).await()
                        done++
                        onProgress(if (total == 0) 1f else done.toFloat() / total)
                        translated
                    }
                }
                out[cue.index] = lines.joinToString("\n")
            }
            return out
        } finally {
            translator.close()
        }
    }

    /**
     * ML Kit wants a plain language code such as "en" or "pt"; a tag like
     * "en-US" or "zh-Hant-TW" is reduced to its first part.
     */
    private fun mlKitLanguage(tag: String?): String? =
        tag?.trim()?.substringBefore('-')?.lowercase()?.takeIf { it.length in 2..3 }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { value -> if (continuation.isActive) continuation.resume(value) }
    addOnFailureListener { error -> if (continuation.isActive) continuation.resumeWithException(error) }
    addOnCanceledListener { if (continuation.isActive) continuation.cancel() }
}
