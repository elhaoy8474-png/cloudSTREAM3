package com.kodastream.app.subtitles

import java.util.Locale

/**
 * The languages offered for subtitle translation.
 *
 * ML Kit translate handles far more than this, but a short list of the ones
 * this app's audience actually asks for beats a list of sixty. Names come from
 * the device locale, so the picker reads in the app's own language.
 */
object SubtitleTranslationLanguages {

    val tags: List<String> = listOf(
        "ar", "en", "fr", "es", "de", "tr", "ur", "fa", "hi", "id",
        "ru", "pt", "it", "nl", "pl", "uk", "ro", "ko", "ja", "zh", "vi", "th",
    )

    fun display(tag: String): String =
        Locale.forLanguageTag(tag).getDisplayLanguage(Locale.getDefault()).ifBlank { tag }
}
