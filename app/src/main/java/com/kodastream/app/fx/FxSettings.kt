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

object FxPolicy {
    /**
     * The tap sound is the one effect that can surprise someone, so it needs
     * all of these: both switches on, the phone ringing rather than silent or
     * vibrating, and the system touch-sounds setting on.
     */
    fun soundAllowed(
        settings: FxSettings,
        ringer: RingerMode,
        systemTouchSounds: Boolean,
    ): Boolean = settings.soundEnabled && ringer == RingerMode.NORMAL && systemTouchSounds
}
