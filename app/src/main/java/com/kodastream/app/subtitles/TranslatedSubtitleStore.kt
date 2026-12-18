package com.kodastream.app.subtitles

import android.content.Context
import java.io.File

/**
 * Where translated subtitles live between plays.
 *
 * Files sit in the app's own storage rather than the cache directory, so a
 * translated episode survives the system reclaiming space; the key carries the
 * source track and the target language, so one episode can hold several.
 */
class TranslatedSubtitleStore(context: Context) {

    private val directory = File(context.filesDir, "translated_subtitles").apply { mkdirs() }

    fun file(key: String): File = File(directory, "$key.srt")

    fun exists(key: String): Boolean = file(key).isFile && file(key).length() > 0

    fun read(key: String): String? = runCatching {
        file(key).takeIf { it.isFile }?.readText()
    }.getOrNull()

    fun write(key: String, content: String): File {
        val target = file(key)
        val temporary = File(directory, "${key}.part")
        temporary.writeText(content)
        // Rename, so a half-written file is never read back as a translation.
        if (!temporary.renameTo(target)) {
            target.writeText(content)
            temporary.delete()
        }
        return target
    }

    fun delete(key: String) {
        file(key).delete()
    }

    /** Bytes on disk, so a settings page can show what translations cost. */
    fun sizeBytes(): Long = directory.listFiles()?.sumOf { it.length() } ?: 0L
}
