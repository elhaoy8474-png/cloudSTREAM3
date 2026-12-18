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
    fun `both switches and a ringing phone are enough to play`() {
        val on = FxSettings(sound = true)
        assertTrue(FxPolicy.soundAllowed(on, RingerMode.NORMAL))
    }

    @Test
    fun `silent and vibrate both silence the tap`() {
        val on = FxSettings(sound = true)
        assertFalse(FxPolicy.soundAllowed(on, RingerMode.SILENT))
        assertFalse(FxPolicy.soundAllowed(on, RingerMode.VIBRATE))
    }

    @Test
    fun `the master switch silences the tap even in normal mode`() {
        val off = FxSettings(master = false, sound = true)
        assertFalse(FxPolicy.soundAllowed(off, RingerMode.NORMAL))
    }

    @Test
    fun `the phone's touch-sounds setting is not part of the rule`() {
        // Regression guard: gating on Settings.System.SOUND_EFFECTS_ENABLED
        // meant the tap never played on phones where it defaults to off.
        val on = FxSettings(sound = true)
        assertTrue(FxPolicy.soundAllowed(on, RingerMode.NORMAL))
    }

    @Test
    fun `the reported result names the reason a tap stayed quiet`() {
        assertEquals(FxPlayResult.PLAYED, FxPolicy.soundResult(FxSettings(sound = true), RingerMode.NORMAL))
        assertEquals(FxPlayResult.OFF, FxPolicy.soundResult(FxSettings(sound = false), RingerMode.NORMAL))
        assertEquals(FxPlayResult.OFF, FxPolicy.soundResult(FxSettings(master = false, sound = true), RingerMode.NORMAL))
        assertEquals(FxPlayResult.SILENT, FxPolicy.soundResult(FxSettings(sound = true), RingerMode.SILENT))
        assertEquals(FxPlayResult.SILENT, FxPolicy.soundResult(FxSettings(sound = true), RingerMode.VIBRATE))
    }

    @Test
    fun `every combination is silent unless both switches and the ringer agree`() {
        for (master in listOf(true, false)) {
            for (sound in listOf(true, false)) {
                for (ringer in RingerMode.entries) {
                    val settings = FxSettings(master = master, sound = sound)
                    val expected = master && sound && ringer == RingerMode.NORMAL
                    assertEquals(
                        "master=$master sound=$sound ringer=$ringer",
                        expected,
                        FxPolicy.soundAllowed(settings, ringer),
                    )
                }
            }
        }
    }
}
