package com.kodastream.app.fx

/**
 * The motion and sound effects as one value, so a screen can react to a change
 * without reading the preferences again.
 *
 * The master switch is not a fourth effect: it gates the three below it. Every
 * effect still keeps its own switch, so turning the master back on restores
 * exactly what the user had chosen before.
 */
data class FxSettings(
    val master: Boolean = true,
    val press: Boolean = true,
    val glow: Boolean = true,
    val sound: Boolean = false,
) {
    val pressEnabled: Boolean get() = master && press
    val glowEnabled: Boolean get() = master && glow
    val soundEnabled: Boolean get() = master && sound
}

/** The phone's ringer mode, reduced to what the tap sound cares about. */
enum class RingerMode { SILENT, VIBRATE, NORMAL }

/** What a request to play the tap actually did, so the settings page can say why. */
enum class FxPlayResult { PLAYED, OFF, SILENT, NOT_READY }

object FxPolicy {
    /**
     * The app's own two switches are the authority; the phone's silent and
     * vibrate modes still win over them. The system's touch-sounds setting is
     * deliberately not consulted: it is off by default on a lot of phones, so
     * gating on it would mean this sound never plays for most people.
     */
    fun soundAllowed(settings: FxSettings, ringer: RingerMode): Boolean =
        settings.soundEnabled && ringer == RingerMode.NORMAL

    /** The same rule, reported rather than reduced to a boolean. */
    fun soundResult(settings: FxSettings, ringer: RingerMode): FxPlayResult = when {
        !settings.soundEnabled -> FxPlayResult.OFF
        ringer != RingerMode.NORMAL -> FxPlayResult.SILENT
        else -> FxPlayResult.PLAYED
    }
}
