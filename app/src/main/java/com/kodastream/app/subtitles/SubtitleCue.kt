package com.kodastream.app.subtitles

/** The subtitle format this app can read well enough to translate safely. */
enum class SubtitleFormat { SRT, VTT }

/**
 * One cue, with its timing line kept exactly as the file wrote it.
 *
 * [timingLine] is never rebuilt from [startMs]/[endMs]: writing the original
 * string back is the only way to promise the timings cannot drift, whatever
 * the file's separator or arrow spacing looks like.
 */
data class SubtitleCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val timingLine: String,
    val text: String,
)

/** A whole file: its format, its cues and the line ending it used. */
data class ParsedSubtitle(
    val format: SubtitleFormat,
    val cues: List<SubtitleCue>,
    val lineEnding: String,
    /** Header lines kept as they were, such as the WEBVTT line and its metadata. */
    val header: List<String> = emptyList(),
)
