package com.kodastream.app.fx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The switches, and the one rule that decides whether a tap may make a sound. */
class FxPolicyTest {
    @Test
    fun `defaults keep motion on and the sound off`() {
        val defaults = FxSettings()
        assertTrue(defaults.master)
        assertTrue(defaults.pressEnabled)
        assertTrue(defaults.glowEnabled)
        assertFalse(defaults.soundEnabled)
    }

    @Test
    fun `the master switch gates every effect without losing its choice`() {
        val chosen = FxSettings(master = false, press = true, glow = true, sound = true)
        assertFalse(chosen.pressEnabled)
        assertFalse(chosen.glowEnabled)
        assertFalse(chosen.soundEnabled)

        val back = chosen.copy(master = true)
        assertTrue(back.pressEnabled)
        assertTrue(back.glowEnabled)
        assertTrue(back.soundEnabled)
    }

    @Test
    fun `each effect keeps its own switch`() {
        val onlyGlow = FxSettings(press = false, glow = true, sound = false)
        assertFalse(onlyGlow.pressEnabled)
        assertTrue(onlyGlow.glowEnabled)
        assertFalse(onlyGlow.soundEnabled)

        val onlySound = FxSettings(press = false, glow = false, sound = true)
        assertFalse(onlySound.pressEnabled)
        assertFalse(onlySound.glowEnabled)
        assertTrue(onlySound.soundEnabled)
    }

    @Test
    fun `the sound needs both switches, a ringing phone and touch sounds on`() {
        val on = FxSettings(sound = true)
        assertTrue(FxPolicy.soundAllowed(on, RingerMode.NORMAL, systemTouchSounds = true))
    }

    @Test
    fun `silent and vibrate both silence the tap`() {
        val on = FxSettings(sound = true)
        assertFalse(FxPolicy.soundAllowed(on, RingerMode.SILENT, systemTouchSounds = true))
        assertFalse(FxPolicy.soundAllowed(on, RingerMode.VIBRATE, systemTouchSounds = true))
    }

    @Test
    fun `the system touch-sounds setting wins over the app switch`() {
        val on = FxSettings(sound = true)
        assertFalse(FxPolicy.soundAllowed(on, RingerMode.NORMAL, systemTouchSounds = false))
    }

    @Test
    fun `the master switch silences the tap even in normal mode`() {
        val off = FxSettings(master = false, sound = true)
        assertFalse(FxPolicy.soundAllowed(off, RingerMode.NORMAL, systemTouchSounds = true))
    }

    @Test
    fun `every combination is silent unless all four conditions hold`() {
        for (master in listOf(true, false)) {
            for (sound in listOf(true, false)) {
                for (ringer in RingerMode.entries) {
                    for (touch in listOf(true, false)) {
                        val settings = FxSettings(master = master, sound = sound)
                        val expected = master && sound && ringer == RingerMode.NORMAL && touch
                        assertEquals(
                            "master=$master sound=$sound ringer=$ringer touch=$touch",
                            expected,
                            FxPolicy.soundAllowed(settings, ringer, touch),
                        )
                    }
                }
            }
        }
    }
}
